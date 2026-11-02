# MaxY section 卸载问题技术报告

日期：2026-11-01（2026-11-02 getSections dense 清理）  
涉及提交：`9b1a942` 及之前 P0-P2 实现，S6/S7 服务端收尾变更  
结论先行：**服务端 block/BE read-through、写入激活、缺失文件负缓存已完成，跨 section 的甘蔗/红石/流体/heightmap/BE 测试已覆盖；客户端仍以 air proxy 作为兼容边界。`getSections()` 固定返回原版 dense 数组，dormant 位置用空 `LevelChunkSection` 占位，不再整列物化。剩余风险集中在跨 dormant 的 neighbor/shape update 时序、light 异步可见性、heightmap 的 column 级语义。**

## 0. 状态更新（2026-11-02，S7 服务端收尾）

服务端 read-through、写入激活、方块实体一致性和缺失文件负缓存已落地；客户端仍保持 air proxy，不改变渲染路径：

- `dormant` 是 MaxY 派生术语，不是原版状态；它由 `FullSectionStatus`/ticket 派生，`DormantSectionHolder` 的 BitSet 只是 read-through 缓存。
- `LevelChunkMixin` 通过 `DormantSectionHolder` 维护每个 section 数组下标的 dormant 标记。
- `LevelChunkBlockAccessMixin` 对 `getBlockState(BlockPos)`、`getFluidState(BlockPos/int)`、`getBlockEntity(BlockPos, EntityCreationType)` 做 HEAD 拦截；`ChunkAccessMixin` 对 `getNoiseBiome(int,int,int)` 做 HEAD 拦截（该方法声明在 `ChunkAccess`，`LevelChunk` 只继承）。
- 仅 `ServerLevel` 生效：dormant section 命中 `SectionStore`，未命中时 `store.load(sectionPos)` 从 section 文件读取；文件缺失/损坏时回退空气/空流体/null，由原版返回空气。
- `LevelChunk.setBlockState` 在写入前物化 dormant section；物化失败时保留原版空气壳写入并输出 debug 日志。
- `LevelChunk.getBlockEntity` 命中 dormant 时先物化/恢复 section（含方块、BE、计划刻、实体、light），再交给原版查询；物化后仍 dormant 或 section 为空时返回 null，避免出现“方块状态是 chest、BE 却是 null”的不一致状态。物化入口有 ThreadLocal 重入 guard，防止 BE 恢复路径再次进入 `getBlockEntity`。
- `SectionStore` 对缺失 section 文件做负缓存：内存未命中且已标记 missing 时直接返回 null，不再同步 stat/读盘；`put`/`getOrCreate`/`save` 成功时移除标记，`delete` 成功后加入标记，`clear` 清空标记。
- `materializeSection` 安装真实 section 后清除标记；`dematerializeSection` 替换空壳后设置标记。`getSections()` 直接返回原版 dense 数组，dormant 位置是空 `LevelChunkSection` 占位，不触发物化。
- 客户端仍收到空 section 更新包、使用空 `LevelChunkSection` 占位，Sodium/Iris 兼容路径未改动。
- 新增 5 个跨 section GameTest（BE 物化、甘蔗计划刻、红石/流体读取、heightmap 一致性、负缓存）；删除 3 个 compat 测试并新增 `getSections` dense 测试后，`runGameTestServer` 40/40 通过。

仍未覆盖：跨 dormant 边界的 neighbor/shape update 没有延迟或跳过；light 恢复仍是异步排队，物化后同 tick 内 layer 可能暂不可见；heightmap 在测试中与 read-through 顶部一致，但仍是 column 级数据，没有 section 级重建。`getSections()` 返回的 dense 数组中，dormant 位置只有空占位，调用方需要走 read-through 才能看到已保存数据。

## 1. 现象

### 1.1 依赖方块被破坏

- 甘蔗等方块在随机刻/计划刻/neighbor update 中读取相邻方块（尤其是下方方块）。
- section 反物化后，`LevelChunk` 中该 section 被替换为 `new LevelChunkSection(biomeRegistry)`，即空气壳。
- 上方仍处于 active section 的甘蔗读取 `pos.below()` 时得到空气，`canSurvive` 返回 false，`SugarCaneBlock.tick` 调用 `level.destroyBlock`，甘蔗被破坏。
- 同类问题会出现在沙子/沙砾下落、红石/观察者、含水方块、作物、支撑类方块、方块实体依赖等所有跨 section 的垂直依赖。

### 1.2 渲染边界与原版 chunk 卸载不一致

- 原版 chunk 卸载是**整列原子卸载**：客户端移除整个 `LevelChunk`，`ViewArea`/`SectionOcclusionGraph` 不再渲染该列；相邻 chunk 的边界面由“邻居 chunk 不存在”这一事实参与编译。
- 当前实现只是把 section 内的 `LevelChunkSection` 换成空气，客户端 chunk 仍然存在，`SectionOcclusionGraph`/`ViewArea` 仍把它当作已加载列；渲染器看到的是“chunk 中间有一层空气”，不是“这个 section 不存在”。
- 结果：边界面的剔除、可见性图、光照、heightmap、方块实体/实体渲染都可能和原版 chunk 卸载表现不同。

## 2. 原版 chunk 系统如何处理

### 2.1 服务端：column 原子生命周期

- `ChunkMap`/`DistanceManager`/`ServerChunkCache` 以 `ChunkPos` 为单位管理加载、ticket、full status、卸载和保存。
- `LevelChunk` 的 `sections` 是固定长度的完整数组；原版没有“部分 section 未加载”的状态。
- chunk 卸载时整个 `LevelChunk` 从 level/chunk map 移除；`ServerLevel.unload` 清空方块实体、注销 tick 容器；不会在已加载 chunk 中留下空气 section。
- 原版因此不需要“垂直邻居已卸载”的语义：同一 `x/z` 的所有 Y 一起卸载，不会出现“上方方块仍 tick、下方 section 不存在”的情况。

### 2.2 服务端：tick 与更新门控

- `ServerLevel.shouldTickBlocksAt(ChunkPos)`、`LevelChunk.isTicking(BlockPos)`、`LevelTicks` 的 `tickCheck`、`ServerChunkCache.isPositionTicking` 等按 chunk/full status 决定是否 tick。
- `LevelTicks` 按 `ChunkPos` 容器调度计划刻；chunk 不 ticking 时不会执行。
- 方块更新通常发生在已加载、已 tick 的 chunk 内；`Level.isLoaded`/`Level.isAreaLoaded`/`getChunk(..., require=false)` 用于避免跨未加载 chunk 的读写。
- 甘蔗的 `SugarCaneBlock.tick` 只在它所在 chunk 被 tick 时执行；`canSurvive` 读取下方/水平方块。原版没有“同列下方 section 未加载但上方仍 tick”的组合。

### 2.3 客户端：chunk 网格与渲染

- `ClientChunkCache` 每个 `ChunkPos` 存一个 `LevelChunk`；`ViewArea` 的 `RenderSection` 网格按 chunk 视距和 `level.getSectionsCount()` 分配。
- `SectionRenderDispatcher.RenderSection.doesChunkExistAt` 用 `level.getChunk(x, z, ChunkStatus.FULL, false) != null` 判断邻居 chunk 是否存在；不存在则边界编译按“邻居缺失”处理。
- `SectionOcclusionGraph`/`ViewArea` 以 chunk 为单位组织可见性；chunk 卸载会移除整列渲染节点。
- `RenderChunkRegion.getBlockState` 从区域内的 `LevelChunk` 读取；区域只包含存在的 chunk。原版没有“chunk 内某个 section 是空气但未卸载”的渲染状态。
- 光照/heightmap 也是 chunk/column 级数据；原版没有 section 级 unload 的客户端缓存。

### 2.4 跨 chunk 的梯子/按钮为什么能维持

这是本次问题最容易误解的地方：原版 chunk 卸载并没有“把方块替换成空气”，也没有在卸载时对相邻 chunk 发 neighbor/shape update。

- `ChunkMap.scheduleUnload` 只做 `ChunkEvent.Unload`、保存、`ServerLevel.unload`、清理方块实体/tick 容器；没有对相邻 chunk 执行 `updateNeighborsAt`。
- 梯子/按钮所在的相邻 chunk 仍是完整 `LevelChunk`，其方块状态没有被修改；没有 `updateShape`/`canSurvive` 调用，所以不会因为“支撑 chunk 卸载”而立即掉落。
- 如果之后确实发生了 neighbor update，`Level.getBlockState` 查询未加载 chunk 时可能按 `require` 语义加载该 chunk，或者返回未加载状态；它不是“已加载 chunk 内部某个 section 被替换成空气”这种确定性的空气状态。
- 原版不保证悬空附着方块永久稳定；但它保证“卸载动作本身不触发一次空气化更新”。这正好解释了为什么梯子/按钮通常能维持，而当前 section 空气壳会导致甘蔗在随机刻/计划刻中被判定失去支撑。

### 2.5 甘蔗等方块的 vanilla 行为

- `SugarCaneBlock.tick`：`if (!state.canSurvive(level, pos)) level.destroyBlock(pos, true);`
- `SugarCaneBlock.canSurvive`：读取 `level.getBlockState(pos.below())`，必要时读取水平相邻方块/流体。
- 原版保证它只在 loaded/ticking chunk 中执行；整列卸载后，该列不再有 active 甘蔗。
- 注意：原版对**水平**跨 chunk 依赖也没有“永久保留邻居数据”的保证；但整列原子卸载至少避免了“同列垂直空洞”这种当前实现独有的破坏路径。

## 3. 当前实现的问题链

### 3.1 反物化路径

`SectionRuntime.dematerializeSection` 当前：

1. 采集 tick/light；
2. 迁移方块实体/实体；
3. 保存 `SectionData`；
4. 用 `sections[index] = createEmptySection()` 替换真实 section；
5. 更新 light section status；
6. 发送空 section 网络包。

`materializeSection` 反向恢复。

### 3.2 直接读方块路径

`LevelChunk.getBlockState(BlockPos)` / `getFluidState(int,int,int)` 直接访问 `this.sections[index]`：

- 休眠 section 的数组元素是空气壳；
- 因此任何仍 active 的邻居方块读取休眠 section 都会得到空气；
- 甘蔗 `canSurvive`、沙子 `canSurvive`、红石连接、流体更新、结构/方块实体逻辑都会看到错误状态。

### 3.3 tick/更新门控不完整

当前已做：

- `ServerLevelMixin` 对 `tickBlock`/`tickFluid` 按 section 门控；
- `LevelChunkMixin.isTicking` 按 section 门控；
- 随机刻稀疏数组；
- 实体/方块实体 section 迁移。

但仍有缺口：

- 方块行为内部的 `getBlockState` 读取没有 section-aware；
- neighbor update 跨 dormant boundary 时仍可能执行；
- `BlockState.updateShape`/`canSurvive` 在 active section 内执行时会读到空气壳；
- heightmap/light 与空气壳不一致；
- 客户端渲染图不知道 section 是 dormant，只知道 chunk 存在。

### 3.4 渲染问题链

- 客户端收到 section 更新包后，把该 section 替换为空 `LevelChunkSection`；
- `LevelChunk` 仍存在，`ViewArea` 的 `RenderSection` 仍存在，`SectionOcclusionGraph` 仍按 chunk 网格处理；
- `RenderChunkRegion` 读取到空气 section，`SectionCompiler` 会按空气进行面剔除/可见性计算；
- 这与原版“整个 chunk 不存在”的边界处理不同：原版邻居缺失时边界面的编译条件、可见性图节点、光照/heightmap 都不同。

### 3.5 为什么“section 粒度存档”不等于“section 粒度卸载”

当前存档确实是 section 粒度的：`SectionStorage` 每个 `SectionPos` 一个文件，`SectionData` 保存方块/群系/BE/实体/tick/light 等。但存档粒度只解决“数据放在哪里”，不自动提供生命周期语义：

- `LevelChunk` 仍然是完整列，`sections` 仍是 dense 数组；没有 section 级 `ChunkAccess`/`LevelChunk` facade 把 dormant section 表达为“未加载”。
- 方块访问没有 section 分支：`getBlockState` 直接读 dense 数组，dormant 位置被写成空气，而不是“未加载/按需加载”。
- neighbor update、`canSurvive`、流体/红石更新没有 section 级边界语义；它们只看到空气。
- tick 门控只覆盖了部分入口（计划刻/随机刻/方块实体/实体），没有覆盖所有方块行为内部的读取。
- heightmap/light 仍是 column/chunk 级；空气壳与 heightmap/light 不一致。
- 客户端没有 section 级缓存/可见性图；`ViewArea`/`SectionOcclusionGraph` 仍按 chunk 工作，空气 section 会被当成真实空气参与渲染编译。
- 网络只发了 section 方块/BE 更新，没有发“该 section 未加载”的完整状态；客户端无法区分“空气”和“未加载”。

所以当前实现是“section 数据缓存 + 空气占位”，不是“section 生命周期”。要到达原版 chunk 卸载的语义级别，需要同时完成：

1. section 级 block 访问（read-through/按需加载/未加载哨兵）；
2. section 级 neighbor/tick/update/heightmap/light 语义；
3. section 级客户端缓存、可见性图和网络状态；
4. 与 vanilla column API 的兼容 facade。

这也是为什么仅把 `SectionStore` 做出来，并不能自动得到“和原版 chunk 同级的 section 卸载”。

## 4. 为什么这不是“原版 chunk 卸载的 section 版”

原版 chunk 卸载的语义是：

> 该 `ChunkPos` 的整列方块、实体、方块实体、tick、光照、渲染、网络状态一起离开生命周期。

当前实现的语义是：

> 该 `ChunkPos` 的 chunk 仍然加载，只有某个 Y 的方块数据被换成空气；实体/方块实体/tick/光照被部分移走，但 block 访问、邻居更新、heightmap、客户端渲染图仍按“chunk 已加载”工作。

这两者不等价。原版没有“chunk 内部空气 section 代表未加载”的概念，因此所有依赖 `LevelChunk.getBlockState` 的原版/模组代码都会把空气当成真实空气，而不是“未加载”。

## 5. 可选修复方案

### 方案 A：立即安全回退（推荐先做）

- 默认关闭 `sectionBlockMaterializationEnabled`，不再把方块 section 替换成空气壳。
- 保留 section 级实体、方块实体、计划刻、随机刻、网络、统计、存储等生命周期；方块数据继续留在 `LevelChunk`。
- 这样甘蔗/渲染问题消失，仍能验证 section 生命周期的大部分行为；代价是方块数据不随 section 休眠而移出内存。
- 适合作为当前 demo 的安全模式，直到方案 B 完成。

### 方案 B：read-through + section-aware 更新（正确的 P2/P4 方向）

1. **block 读取 read-through**
   - `LevelChunk.getBlockState`/`getFluidState`/`getNoiseBiome` 对 dormant section 不返回空气壳，而是查询 `SectionStore`/`SectionAccess` 的已保存数据。
   - 可按需加载目标 section 数据；或在 active/dormant 边界保留轻量 block-state 索引。
   - 这样甘蔗 `canSurvive` 读到真实下方方块，不会被空气破坏。
2. **更新/tick 边界门控**
   - `isSectionTicking`/`isSectionLoaded` 成为所有 tick/更新入口的一等条件；
   - 跨 dormant boundary 的 neighbor update 延迟到 section 激活，或显式跳过；
   - 随机刻/计划刻/方块实体/实体只作用于 active section；
   - 处理 `updateShape`/`canSurvive`/流体/红石等原版路径的边界情况。
3. **heightmap/light**
   - heightmap 仍表示已生成列的最高方块；不要因为 section 休眠而把它当空气；
   - light 需要 section 级采集/恢复，并明确 active/dormant 的客户端光照状态。
4. **客户端 section-aware 渲染**
   - `ViewArea`/`SectionOcclusionGraph`/`RenderSection` 必须知道 section 的 load state；
   - dormant section 应从渲染图/可见性图中移除，而不是以空气 section 参与编译；
   - 边界面的编译要按“section 不存在”处理，类似原版 `doesChunkExistAt`；
   - 这属于 P4 的 `ClientSectionCache`/垂直渲染窗口工作。
5. **网络**
   - 初始 chunk 包和 section 更新包要携带 section load state，而不是只发空气；
   - 客户端缓存按 SectionPos 管理，卸载 section 时移除对应渲染/实体/方块实体状态。

### 方案 C：column 原子回退

- 只要任一 section 需要休眠，就卸载整个 column。
- 行为最接近原版，但放弃 section-first 目标；可作为安全模式/回退路径。

## 6. 建议的修复顺序

1. **立即**：将 `sectionBlockMaterializationEnabled` 默认改为 false，或增加“安全模式”开关，避免继续破坏甘蔗/渲染。
2. **P2 收尾**：实现方案 B 的 block read-through + section-aware tick/update 门控；先服务端，客户端继续保留整列数据与 air proxy（安全模式）。
3. **P4**：实现客户端 `ClientSectionCache`、section-aware `ViewArea`/`SectionOcclusionGraph`/`RenderSection` 和 section 网络状态；再打开方块 section 卸载。
4. **测试**：
   - 跨 section 甘蔗/沙子/红石/流体/方块实体依赖；
   - section 休眠/恢复前后 `getBlockState`/`getFluidState`/`getHeight` 一致；
   - 客户端 chunk 边界 vs section 边界截图对比；
   - 保存/重载、实体/方块实体/tick/light round-trip；
   - 性能对比：active vs dormant section 的 tick/内存/网络成本。

## 7. 工作量与兼容性影响

### 7.1 工作量估算

正确语义不是对当前空气壳的局部修补，而是把 section 提升为真正的生命周期单位，覆盖 P2 剩余部分和 P4 客户端。按一个有 NeoForge 经验、熟悉 1.21.1 chunk/渲染系统的开发者估算：

| 工作包 | 内容 | 估算 |
|---|---|---|
| S-A 服务端 block 访问 | dormant section 的 `getBlockState/getFluidState/getNoiseBiome` read-through、按需加载、缓存、未加载哨兵 | 1-2 周 |
| S-B 更新/tick 边界 | neighbor/shape update 跨 dormant 边界延迟或跳过、section 级 tick/随机刻/计划刻/红石/流体语义 | 1-2 周 |
| S-C heightmap/light | 列级 heightmap 与 section 休眠的一致性、section 级 light 采集/恢复/客户端光照 | 1-2 周 |
| C-A 客户端 section 缓存 | `ClientSectionCache`、按 SectionPos 的接收/卸载/缓存 | 1-2 周 |
| C-B 客户端渲染 | `ViewArea`/`SectionOcclusionGraph`/`RenderSection` 的 section 级可见性、边界编译、dormant section 不按空气参与 | 2-4 周 |
| C-C 网络/实体/BE/光照同步 | section 状态包、实体/方块实体/光照的 section 同步 | 1-2 周 |
| 兼容/测试 | vanilla 行为对照、常见世界生成/渲染/redstone mod、性能与回归 | 1-2 周 |

合计约 **6-12 周**（与 `docs/design.md` 对 P2-P5 的 7-13 周估算同一量级）。如果只做服务端 read-through + 更新门控、不做客户端 section 渲染，约 **3-5 周**，但客户端仍会把 dormant section 当空气，问题只解决一半。

### 7.2 兼容性破坏

#### 硬破坏（不兼容）

- 直接读取 `LevelChunk.sections` 数组或假设 `getSections()` 的元素始终是活数据的 mod：数组仍是完整 dense，但 dormant 位置是空占位；这类 mod 需要改走 read-through 或自行处理空占位。
- 依赖原版客户端 chunk 缓存/整列包的客户端 mod、光影/渲染 mod：自定义 section 协议和渲染缓存后不兼容。
- 直接读写 vanilla chunk NBT section 列表的工具/备份/转换 mod：section 数据在独立文件中，列 NBT 不再完整。
- 依赖 chunk 级实体存储、chunk 级 BE/tick 容器的 mod：需要 section 级适配或 column 原子回退。
- 依赖 `getBlockState` 在未加载区域返回空气/可加载 chunk 的 mod：dormant section 的 read-through/哨兵语义会改变返回值。

#### 软破坏（行为/性能差异）

- 红石/流体/方块更新时序：跨 dormant 边界的更新被延迟到 section 激活，可能改变 contraption 的瞬时行为。
- 随机刻/计划刻/实体 tick：只作用于 active section，边界方块的行为与 vanilla chunk 不完全一致。
- heightmap/light：列级 heightmap 仍表示生成范围，section 休眠后 `getBlockState` 与 `getHeight` 可能短暂不一致；客户端光照需要额外同步。
- 性能：read-through/按需加载可能引入同步 section 加载；需要缓存和异步策略，否则边界查询会变慢。
- `getSections()`：返回原版 dense 数组，dormant 位置是空 `LevelChunkSection`；调用方若直接读取数组会看到空气占位，需走 `getBlockState` read-through 才能拿到已保存数据。

#### 可控破坏（建议的兼容策略）

- 保留 column facade；`getSections()` 固定返回 dense 数组，dormant 用空 section 占位，不整列物化。
- 方块 section 物化/卸载默认关闭，完成服务端 read-through + 客户端 section 渲染后再默认开启。
- 提供 per-dimension / per-mod 的 section 生命周期开关和 column-atomic fallback。
- 自定义 `ChunkGenerator` 通过 `SectionAwareChunkGenerator` opt-in；未接入的生成器走 column 模式。
- 先做服务端 read-through + 更新门控（不改变客户端），再分阶段做 P4；每阶段保留可回退开关。

### 7.3 结论

- 这套语义会把当前“section 数据缓存 + 空气占位”提升为“section 生命周期”，工作量约为当前 P0-P2 垂直切片的 **2-4 倍**，并会触及 P4 客户端。
- 兼容性破坏集中在：直接操作 `LevelChunk.sections`/整列 NBT/原版客户端缓存/红石时序的 mod；普通方块/实体/存储 API 可以通过 read-through 和 dense 空占位保持。
- 如果目标是“和原版 chunk 卸载同级”，就必须接受这部分工作量和兼容边界；如果只做服务端 read-through，可以显著降低破坏，但不能解决客户端渲染不一致。

## 8. 结论

- 当前问题不是单个方块 bug，而是 **section 卸载语义不完整**：把 section 换成空气只实现了“数据腾空”，没有实现原版 chunk 卸载所依赖的整列原子生命周期、block 访问语义和客户端渲染语义。
- 原版 chunk 系统的关键是 **column 原子 + chunk 级 tick/渲染/存储**；它没有“已加载 chunk 内空气 section = 未加载”的概念。
- 在实现 section-aware block 读取、更新门控和客户端渲染之前，不应默认启用方块 section 物化。
