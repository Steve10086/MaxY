# MaxY 交接文档

最后更新：2026-11-02  
当前提交：`9b1a942 Align selftest with server read-through semantics`（getSections dense 清理在工作树中，未提交）  
环境：NeoForge 21.1.265 / Minecraft 1.21.1 / Java 21 / Gradle 9.2.1

## 1. 当前进度

### 已完成并通过验收

- P0：`SectionStatus`/`FullSectionStatus`/`SectionLevel`/`SectionPosKey` 契约，且与 vanilla `ChunkLevel`/`ChunkStatus`/`SectionPos` 对照通过。
- 1024 高度维度 `maxy:maxy_tall`：minY=-64、height=1024，服务端实际加载验证通过。
- P1：`SectionHolder`、`SectionMap`、`SectionDistanceManager`、`SectionTrackingView`、column facade 骨架。
- section 激活范围直接使用玩家有效 chunk view distance（`requestedViewDistance` 与 server `view-distance` 的较小值），没有自定义范围配置。
- 垂直范围由同一视距派生，并限制为 `max(0, (sectionsCount - 2) / 2)`；任一 column active section 数硬上限为 `sectionsCount - 1`，多视图/forced chunk 超限进入 pending，容量释放后自动补位。
- P2：方块、方块实体、实体、计划刻、流体刻、光照的 section 级物化/反物化。
- P2：独立 section 存档：每个 `SectionPos` 一个 gzip NBT 文件，保存方块/群系、BE、实体、tick、light、postprocessing、attachments；不再在保存/卸载前整列 `restoreAllSections`。
- P2：`ColumnStore` 只读包装 vanilla column 的 heightmap/structure/biomes/attachments。
- S6：服务端 dormant read-through：`getBlockState`/`getFluidState`/`getNoiseBiome` 从 `SectionStore`/section 文件读取，写入前自动物化；客户端仍保持 air proxy。
- S7：`LevelChunk.getBlockEntity` 命中 dormant section 时先物化/恢复再到原版查询，物化失败/空 section 返回 null，避免方块状态与 BE 不一致。
- S7：`SectionStore` 缺失文件负缓存；`put`/`getOrCreate`/`save`/`delete`/`clear` 维护失效，重复 miss 不再同步读盘。
- S7：新增 5 个跨 section GameTest（BE、甘蔗计划刻、红石/流体、heightmap、负缓存）。
- getSections 清理：`getSections()` 固定返回原版 dense 数组（长度 `level.getSectionsCount()`），dormant 位置用空 `LevelChunkSection` 占位，不触发整列物化；`/maxy sections` 只保留 status|dump|verify，统计不再包含整列状态字段。
- 客户端：F6 freecam（玩家冻结、鼠标独立转向、WASD 只移动相机）、section 边界调试渲染、F3 HUD。
- 网络：最小 section 方块/方块实体更新包；初始区块包直接读取 dense section 数组，不触发物化。
- 工具：`/maxy selftest`、`/maxy persisttest`、`/maxy loadtest`、`/maxy benchmark`、`/maxy sections status|dump|verify`、`/maxy save`、`/maxy dim`。
- Ensemble 脚本：`scripts/ensemble-test.ps1`（L0-L2 自动化；L3/L4 手动步骤）。

### 尚未实现（后续 P3/P4）

- P3：真正的 section 级 3D 生成管线（`SectionStep`/`SectionPyramid`/`SectionGenerationTask`，section 级 noise/surface/carvers/features/light/spawn/full），生成顺序确定性、同 seed 地形对照。
- P4：完整客户端 `ClientSectionCache`、垂直 `RenderSection` 窗口、完整 section 协议、实体/方块实体/光照 section 同步。
- 旧世界/旧 section 格式迁移。
- 计划刻 `pendingTicks`、light 异步线程、载具/乘客等边缘场景仍未完全覆盖。
- 服务端边界：跨 dormant 的 neighbor/shape update 时序、light 物化后同 tick 可见性、heightmap section 级重建仍待完善。
- `dormant` 是 MaxY 派生术语，不是原版状态；由 `FullSectionStatus`/ticket 派生，`DormantSectionHolder` 的 BitSet 只是 read-through 缓存。`getSections()` 的 dense 数组中 dormant 位置是空占位，不会物化。

## 2. 关键架构

```text
ServerLevel
 ├─ SectionRuntime                 每个维度一个聚合根
 │   ├─ SectionMap                 SectionHolder / ticket / active 集合
 │   ├─ SectionDistanceManager     3D 26 邻域传播
 │   ├─ SectionTrackingView        玩家/forced chunk 的 3D 视图
 │   ├─ SectionStore               SectionData 稀疏内存 + 独立文件存储
 │   └─ ColumnStore                column 元数据只读视图
 ├─ SectionEntityBridge            section 实体提取/恢复/可见性
 ├─ SectionTicks                   block/fluid tick 采集/恢复
 └─ SectionNetwork                 section 更新包
```

### 主要包与文件

- `com.maxy.section`
  - `SectionRuntime`：生命周期、视图、物化/反物化、BE 物化重入 guard、存档接入、命令统计。
  - `SectionStatus`/`FullSectionStatus`/`SectionLevel`/`SectionPosKey`/`SectionResult`。
  - `SectionHolder`/`SectionMap`/`SectionDistanceManager`/`SectionTrackingView`。
  - `SectionEntityBridge`、`SectionTicks`、`ColumnFacade`、`VanillaSectionAccess`、`DormantSectionHolder`。
- `com.maxy.section.store`
  - `SectionData`：section 数据模型。
  - `SectionSerializer`：NBT 序列化（`maxy_format=1`）。
  - `SectionStorage`：每 section 独立 gzip NBT 文件。
  - `SectionStore`：稀疏内存 + dirty + load/save/flush + 缺失文件负缓存。
  - `ColumnStore`：column 元数据只读包装。
- `com.maxy.network`
  - `SectionUpdatePayload`、`SectionNetwork`。
- `com.maxy.client`
  - `FreeCamera`、`MaxYClientEvents`、`SectionDebugRenderer`、`SectionClientHandler`。
- `com.maxy.selftest`
  - `MaxYSelfTest`：`/maxy selftest`。
  - `MaxYPersistTest`：`/maxy persisttest setup|check|clear`。
  - `MaxYEntityLoadTest`：`/maxy loadtest`。
- `com.maxy.gametest`
  - `MaxYGameTests`、`SectionStorageGameTests`、`SectionPersistenceGameTests`、`SectionEntityGameTests`、`SectionReadThroughGameTests`。
- Mixin：
  - `ChunkAccessAccessor`、`ChunkAccessMixin`、`ChunkMapMixin`、`LevelChunkMixin`、
    `LevelChunkBlockAccessMixin`、`ServerLevelAccessor`、`ServerLevelMixin`、
    `PersistentEntitySectionManagerAccess`、`ThreadedLevelLightEngineMixin`、
    `ClientboundLevelChunkPacketDataMixin`、`client.CameraMixin`、`client.MouseHandlerMixin`、
    `MinecraftServerMixin`。
- 文档：
  - `docs/design.md`：设计约束。
  - `docs/p0-p2-completion-plan.md`：P0-P2 收尾拆分。
  - `docs/section-storage-format.md`：section 存档格式。
  - `docs/ensemble-test-plan.md`：L0-L5 测试矩阵。
  - `docs/acceptance-checklist.md`：玩家验收清单。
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
- `LevelChunk.getBlockEntity` 命中 dormant section 时先物化；物化后仍 dormant 或 section 为空则返回 null，不创建新 BE。
- `SectionStore` 负缓存记录缺失 section 文件；`put`/`getOrCreate`/`save` 成功后失效，`delete` 后重新标记，`clear` 清空。
- `dematerializeSection` 采集 tick/light，迁移 BE/实体，保存 section 数据并替换空壳。
- `saveSectionsForChunk` 只处理该 chunk 的 store 条目，不恢复 dormant section 到 `LevelChunk`。
- `onChunkUnload` 保存 + flush 后清理内存，不删除磁盘文件。
- `close`/server stop 保存 dirty section 并 flush。
- 活跃 section 仍由 vanilla chunk 保存；dormant section 由独立文件保存。

## 4. 命令

| 命令 | 权限 | 用途 |
|---|---|---|
| `/maxy selftest` | 2 | 一键自动验收：方块/BE/实体/强制加载/负载证明 |
| `/maxy persisttest setup\|check\|clear` | 2 | 跨重启持久化验收 |
| `/maxy loadtest [count]` | 2 | 召唤 N 个实体，对比 active / moved-out / restored 的实体数和 avgTickMs |
| `/maxy benchmark` | 2 | 输出 sectionsCount、maxPerColumn、lastTick、随机刻、guard、1024 基线 |
| `/maxy sections status` | 2 | 运行时 section 统计 |
| `/maxy sections dump` | 2 | 列出 active section（最多 100 条） |
| `/maxy sections verify` | 2 | 生命周期一致性检查 |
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

当前结果：

- 单元测试：77 passed。
- GameTest：40/40 passed（删除 3 个 compat 测试并新增 1 个 getSections dense 测试后的数量）。
- Ensemble L0/L1：PASS。
- L2 `runServer` 冒烟：需要 `run/eula.txt` 中 `eula=true`；未接受时为 SKIP。此前已单独验证 `maxy:maxy_tall` 实际加载、height=1024。

### 真实客户端

```text
.\gradlew.bat runClient
```

- `/maxy selftest`：26 passed / 0 failed；`load proof maxPerColumn=63/64`；无 DUMMY/ERROR。
- `/maxy persisttest setup` → 重启 → `check`：PASS；石头、箱子、3 钻石、命名僵尸恢复。
- `/maxy loadtest 500`：PASS；实体数 active=500、moved-out=0、restored=500。`avgTickMs` 有波动，建议多跑几次看趋势。

### 已知测试噪声

- `avgTickMs` 受集成服务端传送、区块工作、GC 影响，不作为硬性 PASS 条件；实体数变化是确定性信号。
- 示例模型 `maxy:example_block`/`example_item` 缺失警告与 MaxY 生命周期无关。

## 7. 关键风险与后续建议

1. **P3 生成仍是 vanilla column 生成**：当前 section 生命周期是加载/存档层，不是完整 3D 生成。P3 需要 `SectionStep`/`SectionPyramid`/`SectionGenerationTask`、3D 依赖/写半径、结构 bounding box、feature 垂直写半径。
2. **P4 客户端仍不完整**：初始 chunk 包仍是整列结构；客户端继续使用 air proxy，没有 `ClientSectionCache`、垂直 `RenderSection` 窗口、完整实体/光照 section 同步。
3. **保存路径**：活跃 section 仍会进入 vanilla chunk NBT；dormant section 走独立文件。若要求完全禁止整列 NBT，需要重写 `ChunkSerializer` 的 section 序列化路径。
4. **`getSections()` 语义**：固定返回原版 dense 数组，dormant 位置是空 `LevelChunkSection` 占位，不整列物化；直接读数组的调用方需要接受空占位或改走 `getBlockState` read-through。
5. **服务端边界**：跨 dormant 的 neighbor/shape update 仍可能立即执行；light 恢复走异步队列，物化后同 tick 内 `getDataLayerData` 可能暂为 null；heightmap 仍是 column 级数据，测试只覆盖与 read-through 顶部一致。以上需要延迟/跳过策略或 section 级重建。
6. **方块实体语义**：dormant 的 `getBlockEntity` 现在会触发整 section 物化（含 BE/tick/light），调用方必须接受这次同步加载；空 section/无数据时返回 null，不会创建新 BE。
7. **边缘场景**：载具/乘客、pending ticks、light 异步线程、旧存档迁移仍未完整覆盖。
8. **Freecam**：客户端侧冻结玩家，服务器极端情况下可能回弹；载具/跨维度边界未完全处理。

## 8. 交接检查

- [ ] S6/S7 变更尚未提交，当前 HEAD 为 `355564f`；交接前先 review/commit。
- [x] `gradlew test`、`runGameTestServer`（40/40）、`build` 通过。
- [x] `docs/ensemble-test-plan.md`、`docs/acceptance-checklist.md` 可执行。
- [x] `run/`、`build/` 在 `.gitignore`，不提交测试世界/日志。
- [ ] 交接前确认没有游戏/服务端残留进程。
- [ ] P3/P4 尚未开始。
