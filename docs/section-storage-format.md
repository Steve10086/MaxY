# Section 存储格式（S1/S2）

> **非规范/派生状态，目标以 `docs/design.md` 与 `docs/readme.txt` 为准。** 本文只描述当前存储格式和接入方式，不构成设计目标或生命周期验收。

本文描述 MaxY 独立 section 持久化层，对应 `docs/design.md` 第 8.2 节。S1 实现数据模型、序列化和单 section 文件存储；S2 已把 `SectionRuntime` 的物化、反物化、保存、卸载和关闭路径接入该存储层。

**存储层完成 ≠ section 生命周期完成。** 当前服务端仍是“原版 column 骨架 + section 覆盖层”：`SectionMap`/`SectionHolder`/`SectionDistanceManager` 未权威化，实际激活状态由 `SectionRuntime.activeCounts`/`activeByChunk` 维护；`DormantSectionHolder` BitSet + read-through 是临时兼容层，目标删除。设计模型见 `docs/design.md` 4.3，light 见 7.1，客户端两模式见 9，`getSections()` 见 10.2。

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

- `SectionMap`/`SectionHolder`/`SectionDistanceManager` 权威化；当前实际状态是 `SectionRuntime.activeCounts`/`activeByChunk`。
- 删除 `DormantSectionHolder` BitSet + read-through 临时兼容层，改为 `SectionMap` load-on-access。
- section 级 tick/entity/BE/light 由 holder full status 驱动；当前 `SectionTicks`/`SectionEntityBridge`/`ServerLevelMixin` 仍主要依赖 column 容器/管理器。
- design 7.1 的 column 天空光 + chunk-like block light 完整模型；当前只做到采集/恢复与 `updateSectionStatus` 协同。
- 客户端 section 缓存、网络增量同步和垂直渲染（P4）；当前只有 design 9.1 air proxy。
- 旧世界迁移和整列 region 文件兼容。

本层已能序列化 tick/light/entity 数据，运行时也接入了 `SectionStore`；但“存得下/读得回”不等于“生命周期语义完成”。实体提取/恢复仍沿用现有 `SectionEntityBridge` 路径，tick/light 仍主要依赖 column 调度器。
