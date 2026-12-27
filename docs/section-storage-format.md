# Section 存储格式（S1/S2）

> **非规范/派生状态，目标以 `docs/design.md` 与 `docs/readme.txt` 为准。** 本文只描述当前存储格式和接入方式，不构成设计目标或生命周期验收。

**最终状态（2026-11-08，取代下文旧 current-state 段落）**：D4/P1-P2 功能实现完成并获准纳入主线；最终独立审计 **PASS WITH RISKS**，剩余风险不阻塞 D4 关闭。当前架构：`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表，BFS 止于 `FULL_SECTION_LEVEL`，level 34..44 无 holder 行；source loss demote/dematerialize/recycle；view/entity/block simulation 为 `33/31/32`；ACCESS 为 100 tick bounded lease。D4 不改变本文的 section 存储格式。证据：115/115 单元测试、70/70 GameTest、客户端 autotest `PASS_WITH_WARNINGS` failures=0、`verifyProblems=0`、`restoreDrift=0`；`ChunkHolderMixin` 将增量 light packet 发给所有 tracking 玩家。Sodium/Iris 已通过用户游戏内初步验收，不声称 P4 standalone 已完成。H3 最新：view18 static p50 9.320 / p95 15.567 / p99 21.590ms；horizontal p50 22.878 / p95 53.720 / p99 64.379ms；vertical p50 36.225 / p95 88.083 / p99 146.002ms；H3b vertical 尾延迟为已接受残余，P3/P4 仍冻结/延后。下文旧段落保留为历史。

本文描述 MaxY 独立 section 持久化层，对应 `docs/design.md` 第 8.2 节。S1 实现数据模型、序列化和单 section 文件存储；S2 已把 `SectionRuntime` 的物化、反物化、保存、卸载和关闭路径接入该存储层。

**存储层完成 ≠ section 生命周期完成。** 当前分支 `d4-unified-holder` 从 `1aea640 Archive: D3 masked chunk sync` 开始；D4/P1-P2 稀疏 source-row 实现已在工作区完成（未提交，见 `docs/d4-implementation-record.md`）。最终独立审计 `docs/d4-audit-report.md` 为 **PASS WITH RISKS**：functional D4/P1-P2 sparse source-row 合同通过，115/115 单元测试、66/66 GameTest；性能仅测 idle `viewDistance=3`（p50 2.758ms / p95 4.102ms / p99 5.756ms，rested holders=343/storeSections=343），view-movement/larger-distance/write-heavy、`computedPositions` 簿记、残留 `processUnloads` 重入、pinned-row 扫描成本等风险仍开放，D4 不是最终完成。**2026-11-07 sparse source-row addendum（取代旧 unified/full-ring 表述）**：`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止；level 34..44 不创建 holder 行；source ticket 消失后 demote/dematerialize 并回收；存在真实玩家在线时 strict-view gate 生效，允许 vanilla forced chunk。`SectionRuntime.activeCounts`/`activeByChunk` 是增量派生缓存。D4 不修改本文件描述的 section 存储格式。设计模型见 `docs/design.md` 4.3/4.4，light 见 7.1，客户端两模式见 9，`getSections()` 见 10.2。

## 1. 路径布局

`SectionStorage` 的构造参数 `worldRoot` 是世界根目录，存储层在其下创建 `maxy_sections`：

```text
<worldRoot>/maxy_sections/<dimension namespace>/<dimension path>/<sectionX>/<sectionZ>/<sectionY>.nbt
```

示例：

```text
world/maxy_sections/minecraft/overworld/0/0/0.nbt
world/maxy_sections/minecraft/overworld/0/0/1.nbt
world/maxy_sections/minecraft/overworld/0/0/-1.nbt
world/maxy_sections/maxy/maxy_tall/12/-3/34.nbt
```

- 每个 section 一个独立 gzip NBT 文件，文件名就是 section Y。
- `SectionStorage.fileFor(long sectionPos)` 直接给出目标文件路径。
- 读取 `load(pos)` 只打开 `fileFor(pos)`；同列其他 Y 文件不参与读取、索引或校验。
- 维度路径中的非法路径字符替换为 `_`，`.` 和 `..` 替换为 `_`，避免路径逃逸。

## 2. 写入流程

1. `SectionSerializer.save(data, registries)` 生成 `CompoundTag`。
2. 在目标文件同目录创建临时文件。
3. `NbtIo.writeCompressed(tag, temp)`。
4. 优先 `ATOMIC_MOVE + REPLACE_EXISTING`；文件系统不支持原子移动时退化为普通替换移动。
5. 失败时记录日志、删除临时文件并返回 `false`，不会向调用方抛异常。

`flush()` 当前为同步写入的确认点，总是返回 `true`；写入本身在 `save` 返回前已经完成。

## 3. NBT 结构

版本号：`maxy_format = 1`。

| 键 | 类型 | 内容 |
|---|---|---|
| `maxy_format` | Int | 格式版本 |
| `pos` | Long | `SectionPos.asLong` 打包值，加载时用于位置校验 |
| `status` | String | `SectionStatus.getName()`，例如 `full` |
| `last_access_tick` | Long | 最近访问 tick |
| `section` | ByteArray | `LevelChunkSection.write(FriendlyByteBuf)` 的原始字节，包含方块状态和群系 |
| `block_entities` | List\<Compound\> | 方块实体 NBT 列表；每项包含规范化 `x`/`y`/`z` |
| `entities` | List\<Compound\> | 实体 NBT 列表；每项包含 `UUID` |
| `block_ticks` | List\<Compound\> | 方块计划刻，保持 vanilla `SavedTick` 字段 `i/x/y/z/t/p` |
| `fluid_ticks` | List\<Compound\> | 流体计划刻，格式同上 |
| `block_light` | ByteArray | `LightLayer.BLOCK` 的 2048 字节 `DataLayer` 原始数据 |
| `post_processing` | LongArray | 每 4 个 `short` 打包进一个 `long`（低 16 位在前） |
| `post_processing_size` | Int | 打包前的 `short` 数量 |
| `attachments` | Compound | section 级附件原始 NBT |

只写入 `SectionData` 中实际存在的类别。例如没有 block light 数据时不写 `block_light`，没有附件时不写 `attachments`。序列化不遍历世界总高度，也不访问同列其他 section。

### 3.1 方块与群系

`section` 使用 `LevelChunkSection.write` / `new LevelChunkSection(registry) + read`，与现有 section 网络负载使用同一稳定编码方式。读取时需要 `Registry<Biome>`。

### 3.2 方块实体

每个 List 元素是方块实体完整 NBT，并把 `x`/`y`/`z` 覆盖为 `SectionData` 中的 `BlockPos`。读取时用这三个字段恢复映射键。

### 3.3 实体

每个 List 元素是实体完整 NBT，并把 `UUID` 覆盖为 `SectionData` 中的实体 UUID。缺少 `UUID` 的元素会被跳过并记录警告。

### 3.4 计划刻

计划刻直接保存为 vanilla `block_ticks` / `fluid_ticks` 的 ListTag 元素。S3 可以直接交给 `SavedTick.loadTick` / `SavedTick.loadTickList` 或 `LevelChunkTicks.load` 解析。

### 3.5 Block light

只持久化 `LightLayer.BLOCK` 的 2048 字节 `DataLayer.getData()`。加载时长度不是 2048 的层会被忽略并记录警告。Sky light 不持久化；它由 `SectionSkyLightSources` 模型和原版 light engine 在 section/chunk 加载时重建。

### 3.6 Postprocessing

`post_processing` 按 4 个 16 位值打包进一个 `long`：

```text
long[i] = short[4i] | short[4i+1] << 16 | short[4i+2] << 32 | short[4i+3] << 48
```

`post_processing_size` 是真实元素数，用于去除最后一个 `long` 的填充。

### 3.7 附件

`attachments` 保存 `SectionData` 中的原始 `CompoundTag`，不解释其中附件键。与 `ChunkSerializer` 的 `neoforge:attachments` 内容兼容，但当前不直接调用 `AttachmentHolder`。

## 4. Dirty 语义

- 序列化不写入 `dirty`；`load` 返回的数据始终是 clean。
- `SectionStore.save(pos)` 只在内存数据存在且 `isDirty()` 时写文件，成功后清除 dirty。
- `SectionStore.saveDirty()` 只遍历内存中已 dirty 的 section，不扫描磁盘或高度。
- `SectionStore.load(pos)` 先查内存，未命中才读取该 section 的目标文件；成功加载后缓存到内存。

## 5. 单 section 读取证明

`SectionStorageGameTests.storageReadsOnlyTargetSectionFile` 覆盖以下行为：

1. 保存同一列两个不同 Y 的 section。
2. 破坏并删除另一个 Y 的文件。
3. 重新 `load(target)` 仍然成功且内容一致。
4. 被删除的兄弟文件不会被重新创建。
5. 再加载被删除的 Y 返回空。
6. 覆盖写、`SectionStore` 缓存加载、`saveDirty`、`delete`、`flush` 均单独验证。

## 6. 运行时接入（S2）

`SectionRuntime` 构造时通过 `MinecraftServer.getWorldPath(LevelResource.ROOT)`、维度 key 和注册表创建 `SectionStorage`，并调用 `SectionStore.attachStorage`。路径或注册表不可用时只记录日志，运行时继续以内存模式工作。

- `materializeSection(pos)` 先查内存，未命中再 `SectionStore.load(pos)`；优先安装文件中保存的 section，并用当前 live section 的方块合并保留新写入。
- `dematerializeSection(pos)` 把非空 live section 写入 `SectionData`，清空 access 并标记 dirty；曾被物化但已被玩家清空的 section 会清空数据并删除对应文件；从未物化的文件数据保持不变。
- `saveSectionsForChunk(chunk)` 只处理该 chunk 的 store 条目：dirty 的 dormant section 和 active section 都写入独立文件，不把 dormant section 恢复回 `LevelChunk`。
- `ChunkMapMixin.save` 在 vanilla chunk 保存前调用 `saveSectionsForChunk`，不再调用整列 `restoreAllSections`。
- `onChunkUnload` 先保存该 chunk 的 section，再清理内存条目；不恢复、不删除磁盘文件。
- `close`/`onServerStopping` 保存 dirty section 并 flush，不再把整列 section 恢复到 chunk。
- `SectionRuntime.columns` 使用 `ColumnStore`，并可通过 `getColumnStore(chunkKey)` 访问 column 级 heightmap/structure/biome/attachment 视图。

`restoreAllSections` 整列恢复路径已删除，生产代码没有整列恢复调用。

## 7. 存储层之外未完成的设计项

- D4 稀疏 source-row holder（design 4.4）已关闭：`SectionMap` 是唯一 holder 表，只有 source 位置创建 `SectionHolder` 行；`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止；level 34..44 不创建 holder 行、level <= 33 的 source section 才物化；source ticket 消失后 demote/dematerialize 并回收；ACCESS 100 tick 有界 lease。D4 不改本文件的存储格式；最终独立审计为 PASS WITH RISKS，H3a/H3b view18 性能证据已补齐，其余残余继续跟踪。
- `SectionMap`/`SectionHolder`/`SectionDistanceManager` 权威化已由 D4 实现；`SectionRuntime.activeCounts`/`activeByChunk` 是增量派生缓存，不再是 holder/level 状态来源。最终独立审计为 PASS WITH RISKS。
- 当前工作区未发现 `DormantSectionHolder`/read-through 符号；未物化 section 访问走 `SectionMap.ensureSection`/load-on-access。最终独立审计未发现该层残留。
- section 级 tick/entity/BE/light 由 holder full status 驱动；当前 `SectionTicks`/`SectionEntityBridge`/`ServerLevelMixin` 仍主要依赖 column 容器/管理器。
- design 7.1 的 column 天空光 + chunk-like block light 完整模型；当前只做到采集/恢复与 `updateSectionStatus` 协同。
- 客户端 section 缓存、网络增量同步和垂直渲染（P4）；当前只有 design 9.1 air proxy。
- 旧世界迁移和整列 region 文件兼容。

本层已能序列化 tick/light/entity 数据，运行时也接入了 `SectionStore`；但“存得下/读得回”不等于“生命周期语义完成”。实体提取/恢复仍沿用现有 `SectionEntityBridge` 路径，tick/light 仍主要依赖 column 调度器。
## P1/P2 Closure (2026-11-09)

P1/P2 gate is closed. Evidence: 111/111 unit tests; 74/74 GameTests; client autotest PASS_WITH_WARNINGS failures=0 verifyProblems=0; /maxy selftest 26 passed / 0 failed; persisttest setup -> restart -> check PASS; loadtest 500 PASS. Sodium/Iris compatibility is manual-only initial in-game acceptance and is not part of the automated gate; no P4/standalone claim. P3 is next; P4/P5 and H3 residuals remain. Historical sections above are retained.

---

## 1.0.0 / 1.1.0 存储演进补充（当前生产格式）

> 本节取代上文 S1/S2 单文件 `.nbt` 描述，记录 1.0.0 迁入 Region 文件及 1.1.0 新增的索引与光照压缩字段。历史段落保留供追溯。

### 1. Region 文件布局（`MaxYRegionFiles`）

生产存储不再每区段建独立 `.nbt` 文件，而是按区段 Y 分层使用原版 `RegionFile`（每文件 32×32 区段槽位）：

```text
<worldRoot>/maxy_sections/<dimension namespace>/<dimension path>/<sectionY>/r.<rx>.<rz>.mca
```

- 仅当某个 `<sectionY>` 存在数据时才创建对应目录和 `.mca` 文件，与世界总高度解耦。
- `MaxYRegionFiles` 在 1.1.0 采用 `tableLock`（保护最大 256 个打开文件 LRU 与最大 4096 条缺失负缓存）+ 每 `RegionFile` 细粒度通道锁；解压缩与 NBT 解析在锁外由 `MaxY-SectionRead-*` 线程池（`min(8, max(2, cpus/3))`）并发执行。
- 写入经由串行邮箱 `maxy-section-io-*` 异步落盘，调用方线程先行序列化并通过 `pending` 表保障读写一致性。

### 2. 1.1.0 新增 NBT 可选字段（`maxy_format = 1`，向下兼容）

除表 3 原有字段外，`SectionSerializer` 新增以下可选字段（不存在时向下兼容 1.0.0 存档）：

| 键 | 类型 | 内容与兼容语义 |
|---|---|---|
| `block_light_uniform` | Byte | 当 2048 字节 `block_light` 全为同一字节值时，仅写入该单字节以替代 `block_light` 数组；读取时展开为 2048 字节数组。 |
| `sky_light` | ByteArray | 非均匀的 `LightLayer.SKY` 2048 字节原始数据。 |
| `sky_light_uniform` | Byte | 均匀 `sky_light` 的单字节压缩形式，语义同 `block_light_uniform`。 |
| `sky_source_digest` | Long | 该区段保存时的列天空光遮挡源摘要；重载时若摘要与当前列一致，可直接复用已持久化天空光，避免重算。 |

### 3. 1.1.0 内存索引与 DH 快速恢复路径

- **`knownLayers`**：启动时扫描现存 `<sectionY>` 目录并随写入更新，用于 `SectionStorage.load` 与 `mayHaveSection` 快速短路。
- **`regionLayers`**：按 `ChunkPos.asLong(rx, rz)` 索引每个 region 实际拥有的 `sectionY` 集合（启动扫描 `r.<rx>.<rz>.mca` 文件名并随写入更新）。`loadColumn` 与 `loadColumnSections` 对无记录 region 零分配、零切线程 O(1) 返回空列表；有记录 region 仅探测本 region 实际存在的 Y 层。
- **`loadColumnSections` / `SectionSerializer.loadFullSectionOnly`**：专供 `ColumnSections.restoreSaved`（Distant Horizons 远景叠加）使用，仅验证 `status == full` 并解码 `section` 方块/群系载荷，跳过方块实体、实体、计划刻、光照与附件。
