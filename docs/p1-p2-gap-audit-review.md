# P1/P2 旧标准缺口审计复核

> 复核对象：2026-11-12 的 P1/P2 缺口评审（下称“原审计”）。
> 复核方式：直接读当前工作区源码；vanilla 行为另用 NeoForge 1.21.1 反编译缓存交叉核对。
> 本文是派生评审记录，不覆盖 `docs/design.md` / `docs/readme.txt` 的目标权威。

## 0. 评审口径修订（2026-11-12）

性能测试可以做，但不能作为验收依据。理由成立：区段加载量是 column 的 1/16，当前最重的 tick/entity/network 已经按区段走；剩下的 H 循环即使到 2048 也可能测不出差异。因此最终 gate 改为**代码层面的硬约束**：

- **C1 迭代域**：任何 column 级扫描只能遍历“已加载区段集合”（loaded/materialized/active 按操作语义选择），不得遍历 `0..sectionsCount` 或 `minSection..maxSection`。
- **C2 禁止整列实例化**：不得一次性 `new LevelChunkSection[H]`、不得在 chunk load 时反序列化全部 section、不得在 save 时编码全部 section。
- **C3 禁止整列 section 级信息访问**：不得为了一个 section 去读整列 `getSections()`、整列 BE map、整列 tick 容器、整列 light section、整列 mask/snapshot。
- **C4 外部兼容例外**：vanilla/Sodium/Iris 要求的 dense `getSections()`、full light packet 等只能作为显式 allowlist 的外部适配，必须有 `@VanillaCompat` 类注解/单独包隔离，内部逻辑不得调用。
- **C5 执行方式**：静态扫描 + code review 作为 gate；性能测试只做 smoke，不作为通过条件。

### 0.1 结论

原审计的方向是对的：当前实现确实仍是“column 加载 + section 覆盖层”，多处成本仍与总高度相关。但它把**症状**当成了**根因**，并且有三处把设计明确允许的行为判成了缺口。最重要的结论是：

1. **最大的旧标准缺口原审计没有列**：vanilla `ChunkSerializer` 的整列 section 读写仍然完整执行，而且和 `SectionStore` 形成双份持久化。只改运行时的循环、不改这条 I/O 路径，1024 demo 会有小收益，2048 仍然线性增长。
2. **原审计第 2 条“用 SectionStore.getByChunk 消除扫描”已经有一半落地**：索引和部分调用已经存在（`SectionStore.getByChunk`、`saveSectionsForChunkDetailed`）。缺的是生命周期路径的采用，以及“加载时所有 section 都已被 vanilla 物化”这个前提。
3. **原审计把三类不同成本混成了 O(height)**：
   - 真正由运行时引入、可消除的 H 成本（`onChunkLoad`/`onChunkUnload` 的全列循环、`snapshotLoadedSections`、`flushSkyLightChunk` 每 flush 无条件 `propagateLightSources`）；
   - 只扫描已加载 section 的 L 成本（天空光 block 扫描、random tick、entity storage）；
   - 按列内容 C 计的列级扫描（计划刻、方块实体），它们不是 O(height)，但会被“每个 section 调一次”放大。
   原审计对天空光的判断因此是“结论部分正确、证据不对”：block 扫描确实只扫 loaded section，但 flush 和 per-block `update()` 又确实做了超出 design 7.1 例外的整列/整块工作。
4. **原审计漏了两个正确性问题**：generated section 的 periodic save 可能写入旧快照；section status 有 `SectionData` / `SectionHolder.persistedStatus` / `GeneratedSectionLifecycle` 三个写者，和 design 4.3 的“holder 唯一权威”不一致。
5. **原审计的测试判断还偏乐观**：GameTest 实际跑在 384 高度，`maxy:maxy_tall` 只被注册表断言、从未实例化；`maxPerColumn < sectionsCount` 在单 view 下是公式蕴含的恒真式，不是“高度越大越容易过”。另外 `getLoadProof()` 的 `columnGuardHits` 被硬编码为 `0L`，所谓 cap 断言是空的。

因此：**不要按原审计的顺序直接开工**。应先做 P0 代码契约 + 几个小正确性修复，再切 vanilla 整列 I/O，最后才做 store 权威化、网络、光照、契约。

## 0.2 代码级约束与替代 API

| 禁止的写法 | 现状位置 | 替代 |
|---|---|---|
| `for (int i = 0; i < chunk.getSectionsCount(); i++)` | `snapshotLoadedSections`、`extractInactiveSections`、packet mask | `LoadedSectionSet.forEach`，集合只含 loaded/materialized |
| `for (int y = minSection; y < maxSection; y++)` | `onChunkLoad`/`onChunkUnload`/`releaseColumnLifecycle`/`captureMaterializedSectionsForUnload` | per-chunk holder/materialized index，或 `store.getByChunk` 过滤 `access != null` |
| `chunk.getSections()` / 直接拿 `LevelChunkSection[]` | 生产路径多处；`getSection(index)` | `SectionAccess`/`SectionView` 按 `SectionPos` 访问；数组只允许出现在 `@VanillaCompat` 适配层 |
| `snapshotLoadedSections(chunk)` | `installSkyLightSources`、`hasMissingSkyLightData`、packet mixin | `SectionSkyLightSources.loadedSections` 增量 BitSet，或 runtime 维护的 materialized set |
| `new LevelChunkSection[level.getSectionsCount()]` | vanilla `ChunkSerializer.read` | 不整列反序列化；chunk load 只建 column metadata，section 由 `SectionStore` 按需加载 |
| `ChunkSerializer.write` 编码所有 section | `ChunkMapMixin.save` 调 vanilla 保存 | section payload 只走 `SectionStore`；region 文件不写 section 级数据 |
| `byte[chunk.getSectionsCount()]` mask | `ClientboundLevelChunkPacketDataMixin` | 稀疏 `(sectionIndex, flags)` 编码或 section 级 packet；dense mask 只允许作为外部协议适配 |
| 每次 flush 无条件 `propagateLightSources` | `flushSkyLightChunk:3170` | 每 dirty column `checkBlock`；整 chunk 只在首次 light init 调一次 |
| 每个 section 调 `chunk.getBlockEntities()` / `ticks.getAll()` | `extractBlockEntities`、`SectionTicks.capture` | 一次列扫描 → 按 `SectionPos` 分桶；之后按 section 取桶 |
| `SectionMap` 没有 by-chunk index | `onChunkLoad`/`release` 只能全列扫 | 增加 `SectionMap` by-chunk holder index；`generatedFeatureSections` 改 per-chunk set |

落地方式：先把“已加载集合”做成类型 `LoadedSectionSet`（只有 `forEachLoaded`、`size`、`contains`，**没有** `getSectionsCount()`/`getSections()`/`min..max`），所有 column 级 API 只接受这个类型；这样整列循环在类型层面就写不出来，而不是靠 review 抓。

外部兼容例外用 `@VanillaCompat` 注解（或独立包）标出：`getSections()` dense 数组、full light packet 等只允许出现在这些适配层；静态扫描对注解文件放行，对 `com.maxy.section`/`com.maxy.network` 的生产逻辑零放行。该口径已写入 [design.md 4.6](docs/design.md#L182-L194)。

## 1. 证据边界

- 源码行号基于当前工作区（`git status` 有未提交的 P3 改动）。
- vanilla 行号来自 Gradle 反编译缓存中的 `ChunkSerializer.java`、`ClientboundLevelChunkPacketData.java`，不是仓库文件；它们用来证明“vanilla 仍然全列读写”，不是本项目代码。
- 本文不把 H3 的 wall-clock 数字当作新证据；只引用已有 `docs/h3-performance-optimization-plan.md` 的结论。

## 2. 先统一复杂度口径

设：

- **H** = 该维度配置的 section 总数。1024 高度是 64，2048 是 128。
- **M** = 当前列里被 materialize 的 section 数。理想状态应约等于 L。
- **L** = 当前列里 loaded/active 的 section 数，即 holder 在 data level 的 section。
- **C** = 当前列的内容量（计划刻、方块实体、实体等）。

原审计说“O(height)”时，实际混用了 H、M、L、C 四种量。判断一个操作是不是缺口，关键不是“循环上界是不是 H”，而是：

> 当 H 翻倍、L 不变时，这个操作的工作量是否翻倍？

只有回答“是”的运行时路径，才是真正的高度耦合缺陷。

## 3. 逐条判定

| # | 原审计主张 | 代码证据 | 判定 | 修正 |
|---|---|---|---|---|
| 1 | 数据权威仍是 `LevelChunkSection`；`materializeSectionInternal`、`attachAccess`、`SectionData` 都以 live section 为主 | [SectionRuntime.java:1712](src/main/java/com/maxy/section/SectionRuntime.java#L1712)、[1752-1761](src/main/java/com/maxy/section/SectionRuntime.java#L1752-L1761)、[795-807](src/main/java/com/maxy/section/SectionRuntime.java#L795-L807)；[ChunkAccessAccessor.java:16-17](src/main/java/com/maxy/mixin/ChunkAccessAccessor.java#L16-L17) | **成立，且 4.6 后内部整列数组访问是违规** | 按 section 安装/读取一个 `LevelChunkSection` 仍允许；但 `getSections()`/整列数组/整列物化不再允许，`SectionStore` 必须成为 section 数据的 runtime 权威，`LevelChunkSection[]` 只保留为外部兼容 view。 |
| 2 | `SectionStore` 只是持久化/缓存，不是加载中 section 的权威 | [SectionStorage.java:88-111](src/main/java/com/maxy/section/store/SectionStorage.java#L88-L111)；[SectionSerializer.java:54-65](src/main/java/com/maxy/section/store/SectionSerializer.java#L54-L65)、[200-210](src/main/java/com/maxy/section/store/SectionSerializer.java#L200-L210)；[SectionRuntime.java:2094-2102](src/main/java/com/maxy/section/SectionRuntime.java#L2094-L2102) | **成立（对 loaded section）** | `SectionStore` 是真正的 per-section 持久化和 dematerialized 快照；但 loaded section 的写权威仍在 live array。4.6 要求把它提升为 runtime 权威，否则无法满足“不得整列访问”。 |
| 3 | `VanillaSectionAccess` 不能承载 stored/lazy data | [VanillaSectionAccess.java:22-24](src/main/java/com/maxy/section/VanillaSectionAccess.java#L22-L24) 固定返回 FULL；[SectionAccess.java:3-9](src/main/java/com/maxy/section/SectionAccess.java#L3-L9) 只有 3 个方法 | **事实成立，严重性夸大** | P3 的 exposure barrier 明确只暴露 FEATURES/FULL 的 live section（[p3-generation-design.md:409-417](docs/p3-generation-design.md#L409-L417)）。stored/lazy access 是 P4 standalone 的需求，不是 P1/P2 gate。 |
| 4a | `onChunkLoad` 遍历完整 section 数 | [SectionRuntime.java:1577-1597](src/main/java/com/maxy/section/SectionRuntime.java#L1577-L1597) | **成立，可消除** | holder 是稀疏的，绝大多数迭代是 no-op；需要 per-chunk holder index 或直接迭代 `store.getByChunk` + holders。 |
| 4b | `onChunkUnload`、`captureMaterializedSectionsForUnload`、`releaseColumnLifecycle` 遍历完整 section 数 | [1608](src/main/java/com/maxy/section/SectionRuntime.java#L1608)、[2114](src/main/java/com/maxy/section/SectionRuntime.java#L2114)、[1655](src/main/java/com/maxy/section/SectionRuntime.java#L1655) | **成立，可消除** | `captureMaterializedSectionsForUnload` 完全可以用 4 行后已经使用的 `store.getByChunk`（[1618](src/main/java/com/maxy/section/SectionRuntime.java#L1618)）；`releaseColumnLifecycle` 用 per-chunk holder index。 |
| 4c | `discard...`、`extractInactiveSections` 遍历完整 section 数 | [1646](src/main/java/com/maxy/section/SectionRuntime.java#L1646)、[509-517](src/main/java/com/maxy/section/SectionRuntime.java#L509-L517)、[2225-2234](src/main/java/com/maxy/section/SectionRuntime.java#L2225-L2234) | **混合** | `discardGeneratedFeatureSections` 应改成 per-chunk set；`discardPartialGeneratedSections` 在生产路径没有调用者（只有 GameTest），是死代码；`extractInactiveSections` 在“vanilla 已把 H 个 section 全物化”的前提下，本来就只能处理 H 个输入，索引救不了它——根因是加载路径。 |
| 4d | P1/P2 本身就有 O(height) 生命周期成本 | 同上 + vanilla 整列 I/O | **成立，但根因不在这几个循环** | 这些循环是叠加成本；真正的主成本是 vanilla `ChunkSerializer` 和 `LevelChunk` 全列数组。见第 4 节。 |
| 5 | Light 依赖完整高度；`fillFrom`/`recomputeColumn` 从最高 section 扫到 minY；`installSkyLightSources` 依赖完整 column snapshot | [SectionSkyLightSources.java:59-104](src/main/java/com/maxy/section/SectionSkyLightSources.java#L59-L104)、[284-320](src/main/java/com/maxy/section/SectionSkyLightSources.java#L284-L320)；[SectionRuntime.java:3108-3118](src/main/java/com/maxy/section/SectionRuntime.java#L3108-L3118) | **部分成立，且原审计低估了真正的越界点** | block 扫描只在 loaded section（L）；`fillFrom`/`install` 的 H 是每列一次的循环开销。但 `flushSkyLightChunk` 每次 flush 无条件调 `propagateLightSources`（[3170](src/main/java/com/maxy/section/SectionRuntime.java#L3170)），这是整 chunk × 全 light section 的 vanilla 初始化路径，超出 design 7.1 的 per-column `checkBlock` 例外（[design.md:290](docs/design.md#L290)）；per-block `update()` 也做整列重算（[110-115](src/main/java/com/maxy/section/SectionSkyLightSources.java#L110-L115)），vanilla 是 edge-local + early-out。 |
| 6 | Network 仍按完整 chunk section 数构建；mixin 分配/遍历完整 mask；`SectionNetwork` 发送完整 chunk packet | [ClientboundLevelChunkPacketDataMixin.java:58-98](src/main/java/com/maxy/mixin/ClientboundLevelChunkPacketDataMixin.java#L58-L98)；[SectionNetwork.java:55-63](src/main/java/com/maxy/network/SectionNetwork.java#L55-L63) | **成立，且原审计低估了** | 实际是“vanilla 先全列序列化一次，mixin 再对 changed section 序列化一次”：vanilla `calculateChunkSize` + `extractChunkData` 都是 H 循环，mixin 在 `TAIL` 才替换 buffer。每次更新是 2×H + changed，而不是 H + changed。 |
| 7 | `ensureSectionAccess` 没有 `ColumnStore` 就 `NO_COLUMN`；P3 runner 也以 loaded column 为入口；即使 store 有数据也无法脱离 LevelChunk 访问 | [SectionRuntime.java:583-585](src/main/java/com/maxy/section/SectionRuntime.java#L583-L585)、[1700-1703](src/main/java/com/maxy/section/SectionRuntime.java#L1700-L1703) | **设计规定，不是缺口** | design 4.4 要求“level <= FULL 且 column 已加载的 source section 才允许物化”（[design.md:157](docs/design.md#L157)）；P3 明确 runner 不 `getChunk`、不建 `ColumnStore`，缺列就 defer（[p3-generation-design.md:389-393](docs/p3-generation-design.md#L389-L393)、[414-418](docs/p3-generation-design.md#L414-L418)）。store 层本身不依赖 column；只有 runtime 的物化/光照/群系依赖。 |
| 8 | `SectionHolder` 只有 future 和单一 persisted status，没有 data handle；FULL 和生成生命周期只能在 holder 外合成 | [SectionHolder.java:15](src/main/java/com/maxy/section/SectionHolder.java#L15)、[67-76](src/main/java/com/maxy/section/SectionHolder.java#L67-L76)、[110-127](src/main/java/com/maxy/section/SectionHolder.java#L110-L127) | **夸大** | holder 已有 per-status futures、data handle（future 结果）、persisted status、full status、refcount；design 只要求“句柄和 future，类比 ChunkHolder”（[design.md:44](docs/design.md#L44)）。真正的 contract 小问题是 `SectionAccess.getStatus()` 固定 FULL（[VanillaSectionAccess.java:22-24](src/main/java/com/maxy/section/VanillaSectionAccess.java#L22-L24)），以及 status 三写者。 |
| 9 | Column 元数据仍绑定 LevelChunk；没有独立的 column metadata store/facade | [ColumnStore.java:24-37](src/main/java/com/maxy/section/store/ColumnStore.java#L24-L37)；[ColumnFacade.java:11-55](src/main/java/com/maxy/section/ColumnFacade.java#L11-L55) | **一半不成立** | facade 已经存在（`ColumnStore`/`ColumnFacade`），只是只读包装 live `LevelChunk`。独立性是 P4 standalone 的事（[design.md:342-350](docs/design.md#L342-L350)），P3 反而要求 column 元数据先可用（[p3-generation-design.md:69](docs/p3-generation-design.md#L69)）。 |
| 10 | Tick、entity、block entity 生命周期仍是 column 级；单 section 操作会触发 whole-column 扫描 | [SectionTicks.java:35-54](src/main/java/com/maxy/section/SectionTicks.java#L35-L54)；[SectionRuntime.java:2972-3006](src/main/java/com/maxy/section/SectionRuntime.java#L2972-L3006)；[SectionEntityBridge.java:121-163](src/main/java/com/maxy/section/SectionEntityBridge.java#L121-L163) | **混合，且不是 O(height)** | entity 已经按 `SectionPos` 索引（`getExistingSectionPositionsInChunk`），不是 whole-column 高度扫描；tick/BE 是 O(C) 列内容扫描，不是 O(H)。但它们在 `extractInactiveSections` 里每个 section 调一次，形成 O(M × C) 的放大；真正该修的是“每个 section 扫一遍列内容”。 |
| 11 | 测试没有覆盖 scaling；只证明 1024；`MaxYGameTests` 只断言 `maxPerColumn < sectionsCount` | [maxy_tall.json](src/main/resources/data/maxy/dimension_type/maxy_tall.json) 只有 1024；[MaxYGameTests.java:150](src/main/java/com/maxy/gametest/MaxYGameTests.java#L150)、[410](src/main/java/com/maxy/gametest/MaxYGameTests.java#L410) | **成立，但措辞夸大** | 确实没有 1024 vs 2048 对照；但 `MaxYGameTests` 在 [232-239](src/main/java/com/maxy/gametest/MaxYGameTests.java#L232-L239) 和 [418-437](src/main/java/com/maxy/gametest/MaxYGameTests.java#L418-L437) 也断言了精确 active window，不只是 `maxPerColumn < sectionsCount`。弱断言需要换掉，但不是唯一覆盖。 |

## 4. 原审计漏掉/低估的五个更大问题

### 4.1 vanilla 整列 section 读写仍在执行，且与 SectionStore 双份持久化

证据链：

- `ChunkMapMixin.save` 先调用 `original.call(chunk)`，也就是完整的 vanilla chunk 保存，然后再调用 `saveDirtySectionsForChunk`（[ChunkMapMixin.java:22-27](src/main/java/com/maxy/mixin/ChunkMapMixin.java#L22-L27)）。
- 仓库里没有 `ChunkSerializer` mixin；生产代码也没有拦截 `ChunkSerializer.write/read`。
- NeoForge 21.1.265 反编译的 `ChunkSerializer.write` 会从 `minLightSection` 到 `maxLightSection` 遍历，并对每个 section 编码 `block_states` 和 `biomes`（`ChunkSerializer.java:317-350`）；`read` 会分配 `LevelChunkSection[level.getSectionsCount()]` 并解析所有 section tag（`ChunkSerializer.java:95-104`）。
- `SectionRuntime` 又在 `saveSectionsForChunkDetailed` 里对同一批 section 写 `maxy_sections/<x>/<z>/<y>.nbt`（[SectionRuntime.java:2249-2265](src/main/java/com/maxy/section/SectionRuntime.java#L2249-L2265)）；unload 时还强制保存一次（[1609](src/main/java/com/maxy/section/SectionRuntime.java#L1609)）。

后果：

- 每次 column save/load 仍然是 H 级，且 section 数据写了两份（region 文件 + per-section 文件）。
- 这直接违反 design 8.3“保存/加载只遍历 dirty/active section”和 10.2“原版整列保存路径不作为 section 存储路径”（[design.md:325](docs/design.md#L325)、[398-400](docs/design.md#L398-L400)）。
- 只把 `onChunkUnload` 的循环换成 `getByChunk`，不会改变这个主成本。

这是原审计缺失的最大一项，应该排在“store 权威化”之前。

### 4.2 网络更新是“两次全列 + 一次增量”，不是“一次全列”

- vanilla `ClientboundLevelChunkPacketData(LevelChunk)` 先在 `calculateChunkSize` 里遍历所有 section 求大小（`ClientboundLevelChunkPacketData.java:72-80`），再在 `extractChunkData` 里把所有 section 写入 buffer（`88-92`）。
- MaxY 的 mixin 在构造器 `TAIL` 才把 `buffer` 替换成只含 changed section 的负载（[ClientboundLevelChunkPacketDataMixin.java:40-98](src/main/java/com/maxy/mixin/ClientboundLevelChunkPacketDataMixin.java#L40-L98)）。
- 所以每次 section 更新实际做了：vanilla 全列计算 + vanilla 全列序列化 + MaxY 按 changed 再序列化。`SectionNetwork.sendChunk` 每个 chunk 每次变更构造一个这样的 packet（[SectionNetwork.java:55-63](src/main/java/com/maxy/network/SectionNetwork.java#L55-L63)）。

H3 文档已经确认垂直移动尾延迟由 full-chunk network sends 主导（[h3-performance-optimization-plan.md:167](docs/h3-performance-optimization-plan.md#L167)）。原审计只说“完整 packet”，没有指出 double serialization，导致修复方案（只做 changed mask）会漏掉一半成本。

### 4.3 每个 section 的 capture 都会扫一遍列内容，形成 O(M × C)

- `SectionTicks.capture` 对 `blockTicks.getAll()` / `fluidTicks.getAll()` 全量过滤 + `removeIf`（[SectionTicks.java:35-54](src/main/java/com/maxy/section/SectionTicks.java#L35-L54)）。
- `extractBlockEntities` 对 `chunk.getBlockEntities()` 全量过滤（[SectionRuntime.java:2972-3006](src/main/java/com/maxy/section/SectionRuntime.java#L2972-L3006)）。
- 这些方法由 `captureSectionState` 每个 section 调一次（[2094-2102](src/main/java/com/maxy/section/SectionRuntime.java#L2094-L2102)），而 `extractInactiveSections` 在 column load 时会对所有非空 section 逐个调用（[2225-2234](src/main/java/com/maxy/section/SectionRuntime.java#L2225-L2234)）。

这不是 O(H)，但在“M 个非空 section × C 个 tick/BE”下会放大；如果 C 随 M 增长，接近二次。修复方式是“一次列扫描 → 按 section 分桶”，而不是继续按 section 调全列 API。

### 4.4 天空光 flush 超出 design 7.1 的 per-column 例外

- `flushSkyLightChunk` 在 drain 完 dirty columns 后，**无条件**调用 `propagateLightSources(chunk.getPos())`（[SectionRuntime.java:3162-3170](src/main/java/com/maxy/section/SectionRuntime.java#L3162-L3170)），即使 `dirtyColumns` 为空也照调。
- vanilla `SkyLightEngine.propagateLightSources` 是整 chunk 初始化路径：从 `getTopSectionY - 1` 到 `getBottomSectionY` 逐 section、每个 16×16 列写 DataLayer/入队。design 7.1 规定的却是每个 dirty column 调 `checkBlock`，由原版 `updateSourcesInColumn` 传播（[design.md:290](docs/design.md#L290)）。这把“每 column 例外”升级成了“每次 section 载入/卸载都整 chunk 重算”。
- `SectionSkyLightSources.update` 在每个 light-affecting block change 时做整列 `recomputeColumn`（[110-115](src/main/java/com/maxy/section/SectionSkyLightSources.java#L110-L115)）；vanilla `ChunkSkyLightSources.update` 有 early-out，只测上下两个 edge，必要时才向下找 source。design 的例外是“column 中活动 section 变化”，不是“每个方块修改”。
- `recomputeColumn` 从 `highestLoadedSectionY` 一路递减到 `minSection`，逐个跳过未加载 ID（[289-296](src/main/java/com/maxy/section/SectionSkyLightSources.java#L289-L296)）；未加载 section 等价空气，应该直接迭代 `loadedSections` 的 set bits 或维护 `lowestLoadedSectionY`。

这一项原审计的结论“Light 依赖完整高度”反而比我最初判断的更接近事实；但它的证据（block 扫描）不对，真正的问题是 flush/update 的整块路径和未加载 ID 遍历。现有测试只断言 block read 数（`SectionSkyLightGameTests:580-584`），没有 section-iteration 计数，所以这些成本当前 gate 看不见。

### 4.5 测试 gate 的实际高度与“cap”断言

- GameTest 实际运行在 384 高度（overworld，24 sections），`maxy:maxy_tall` 只被注册表断言，GameTest 里 `server.getLevel(TALL_DIMENSION)` 为 null，从未真正实例化 1024 世界（[MaxYGameTests.java:74-103](src/main/java/com/maxy/gametest/MaxYGameTests.java#L74-L103)；运行日志 [gametest-p3.4-cancel-stress.log:699](run/logs/gametest-p3.4-cancel-stress.log#L699) 只列出 overworld 384）。
- `maxPerColumn < sectionsCount` 在单 view 下是 `maxVerticalRadius = (sectionsCount-2)/2` 与 `viewRadiusY = min(vd, maxVerticalRadius)` 共同蕴含的恒真式：窗口 ≤ `sectionsCount-1`，在任何高度都必然通过。384 下是 21/24，1024 下是 21/64，2048 下是 21/128；它不是“越高越容易过”，而是“单 view 永远过”。
- `getLoadProof()` 的 `columnGuardHits` 直接返回 `0L`（[SectionRuntime.java:2299-2304](src/main/java/com/maxy/section/SectionRuntime.java#L2299-L2304)），`activeByChunk` 也没有 cap；因此 `guardHits() == 0` 的断言是空的，文档里“guardHits 可 > 0”的说法是过期描述。
- 唯一在 1024 下运行的自动化路径是 `ProtoChunk` 生成 facade（`VanillaSectionGenerationGameTests.tallHeightSectionsUseOneSectionWindow`），不经过 `SectionRuntime` 生命周期；1024 的 runtime 只在手工 `/maxy selftest` 里跑。

结论：原审计说“测试只证明 1024”并不准确——自动化测试连 1024 都没跑；但“测试没有 scaling 覆盖”这个结论成立。

### 4.6 按 C1-C4 的当前违规清单

| 违规点 | 违反 | 处理 |
|---|---|---|
| vanilla `ChunkSerializer.read/write` 整列 section | C2/C3 | P1 拦截；只保留 column metadata |
| `ChunkMapMixin.save` 先跑 vanilla 整列保存 | C2 | P1 改为 section 存储唯一路径，region 不写 section payload |
| `onChunkLoad` / `releaseColumnLifecycle` / `captureMaterializedSectionsForUnload` 的 `min..max` 循环 | C1 | P2 改 per-chunk holder/materialized index |
| `snapshotLoadedSections` | C1/C3 | 用增量 `loadedSections` 或 `store.getByChunk` |
| `extractInactiveSections` 遍历 `0..sectionsCount` | C1 | P1 后只处理 materialized 集合；P2 改索引 |
| `hasMissingSkyLightData` 每 tick snapshot | C1/C3 | 增量 loaded BitSet |
| `SectionSkyLightSources.fillFrom/recomputeColumn` 的 H 循环 | C1 | 迭代 loaded set bits；block 扫描本来就是 L |
| `flushSkyLightChunk` 无条件整 chunk `propagateLightSources` | C3 | 只做首次 init；常规按 dirty column `checkBlock` |
| `SectionSkyLightSources.update` per-block 整列重算 | C1/C3 | vanilla edge-local + early-out |
| `extractBlockEntities` / `SectionTicks.capture` 每个 section 扫整列 | C3 | 一次列扫描 + per-section bucket |
| `ClientboundLevelChunkPacketDataMixin` 的 `byte[sectionsCount]` mask + snapshot | C1/C3 | 稀疏 mask/section packet；dense 只允许 `@VanillaCompat` |
| `SectionNetwork` 构造 full `ClientboundLevelChunkWithLightPacket` | C3/C4 | 只走 `@VanillaCompat` 外部协议；内部先生成 sparse payload |
| `ChunkAccessMixin.getHighestFilledSectionIndex` | C4 | 保留为 vanilla 签名适配；不得被内部逻辑调用 |
| `VanillaSectionFeatureRegion.preflight` 的 `min..max` | C1 | 改迭代 generation window / loaded final-state 集合 |

> 说明：`getSections()` dense 数组和 full light packet 本身可以作为 C4 外部例外保留；上表标 C3/C4 的点是“内部逻辑在构造/消费它们”，不是“外部协议存在”。

## 5. 哪些“O(height)”其实是假的或被设计豁免

1. **天空光 block 工作不是 O(H)，但 flush/update 确实越界**：`fillFrom`/`recomputeColumn` 的 16³ block 扫描只发生在 loaded section，block 工作量是 O(L × 16³)；H 是循环上界。design 7.1 把 column 级更新列为显式例外。但 4.4 的 `propagateLightSources` 和 per-block 整列 `update()` 超出了这个例外，不能一起豁免。
2. **网络 mask 的 O(H) 是 vanilla 线格式的一部分**：`ClientboundLevelChunkPacketData` 的 section 数据按索引隐式排列，客户端需要每个 index 的 mask 字节；在 Sodium/Iris compat 模式下这是契约成本。真正的缺陷是“构造器先全列序列化”，不是 mask 存在。
3. **entity 生命周期不是列扫描**：`SectionEntityBridge` 用 `EntitySectionStorage` 的 `SectionPos` 索引；`refreshChunk`/`extractInactiveEntities` 只遍历该 chunk 里有实体的 section。
4. **tick/BE 是 O(C)，不是 O(H)**：它们与配置高度无关，只与列内容有关；问题在“每个 section 重复调用”，不在高度。
5. **`NO_COLUMN` 是设计要求**：design 4.4 和 P3 明确不允许 section access/generation 强制加载 column；缺少 column 就 defer 是正确行为。
6. **holder/access 契约不是当前 blocker**：P3 的 exposure barrier 和 scheduler 已经在现有 holder/future 上工作；重设计会引入无谓风险。
7. **ColumnStore 不是“没有 facade”**：facade 存在，只是只读包装；独立性是 P4 的工作。

## 6. 修正后的复杂度矩阵

| 操作 | 当前实际 | 目标 | 判定 |
|---|---|---|---|
| vanilla `ChunkSerializer.read` | O(H) 解析 + 分配 H 数组 | O(column metadata + L) | **根因，必须切** |
| vanilla `ChunkSerializer.write` | O(H) 编码 + 双份写盘 | O(column metadata + dirty/active) | **根因，必须切** |
| `onChunkLoad` holder/ACCESS 循环 | O(H) 查找 | O(L_h) | 可修，次要 |
| `extractInactiveSections` | O(M) 输入，M≈H（刚加载） | O(L) 输入 | 依赖“加载时不整列物化” |
| `captureMaterializedSectionsForUnload` | O(H) 查找，实际 M 个 | O(M) | 可修，容易 |
| `releaseColumnLifecycle` / `discardGeneratedFeatureSections` | O(H) 簿记 | O(L_h) / O(1) per chunk | 可修，容易 |
| `snapshotLoadedSections` | O(H)，每 packet / 每 tick 光照检查 | O(L) 或增量 BitSet | 可修，热路径 |
| `hasMissingSkyLightData` | 每 tick O(H)（light 未就绪时） | O(L) | 可修，热路径 |
| `flushSkyLightChunk` | 每次 flush 整 chunk × 全 light section `propagateLightSources` | 每 dirty column `checkBlock`；整 chunk 只做一次初始化 | **超出设计例外的缺陷** |
| `SectionSkyLightSources.update` | 每个 light-affecting block change 整列重算 | vanilla edge-local + early-out | **缺陷** |
| `SectionSkyLightSources.recomputeColumn` | O(configured span) 循环 + block 工作 O(L) | 迭代 loaded set bits | 可修；block 工作不是 H |
| network packet | 2×O(H) + O(changed) | O(changed) + 小 header | 需要 section 级协议 |
| random tick | O(active block-ticking) | 不变 | 已 decoupled |
| entity visibility | O(sections with entities) | 不变 | 已 indexed |
| tick/BE capture | O(M × C) | O(C) per column + bucket | 需要分桶 |
| `getByChunk` 保存 | O(store entries in column) | 不变 | 已 indexed |
| `columnGuardHits` / cap | 恒为 0，无 cap | 真实 cap + 计数 | **门禁空洞** |

## 7. 修正后的修复顺序

### P0：代码契约与静态门禁（1-2 天）

**不再以“先测量再修”开场**。性能测试可以做，但在这里不可能证明差异；gate 改为静态可判定的代码契约。

1. 定稿 `LoadedSectionSet` / `SectionView` 类型：只暴露 `forEachLoaded`、`size`、`contains`，**不暴露** `getSectionsCount()`、`getSections()`、`getMinSection()`/`getMaxSection()`。
2. 加 `@VanillaCompat` 注解（或独立包），只允许外部适配层使用 dense array / full packet / full mask；生产逻辑零放行。
3. 加静态扫描脚本（`scripts/check-section-contract.ps1` 或 Gradle `checkSectionContract`），扫描 `src/main/java`：
   - `getSectionsCount()` / `getSections()` / `getMinSection()`/`getMaxSection()` 出现在循环条件；
   - `snapshotLoadedSections`；
   - `new LevelChunkSection[`;
   - `new byte[...sectionsCount]` / `mask`;
   - 每个 section 调 `getBlockEntities()` / `ticks.getAll()`；
   - `propagateLightSources` 出现在 steady-state flush。
   只对 `@VanillaCompat` 文件和 `src/test`/`gametest` 放行。
4. 先跑一遍基线，把当前违规列成白名单，白名单只减不增；新代码一旦触发 pattern 直接 fail。

Gate：静态扫描 0 个非白名单违规；`LoadedSectionSet` 类型存在且没有整列访问方法；`@VanillaCompat` 文件列表可审计。性能计数器和 384/1024/2048 对照保留为 P6 的 smoke，不作为 P0 gate。

### P0.5：三个正确性修复 + 一个门禁修复（1-2 天）

1. **generated section 保存旧快照**：`SectionSerializer.sectionOf` 优先 `data.getSection()`（[SectionSerializer.java:200-210](src/main/java/com/maxy/section/store/SectionSerializer.java#L200-L210)），但 `markGeneratedSectionFull` 只设置 access、不刷新 `data.section`（[SectionRuntime.java:1867-1892](src/main/java/com/maxy/section/SectionRuntime.java#L1867-L1892)）。在 periodic save 前写入旧快照。修复：`markGeneratedSectionFull` 里 `data.setSection(section)`，或让 `sectionOf` 优先 access；加“生成覆盖旧存档后写方块 → save → load”测试。
2. **status 三写者**：`SectionData.status`、`holder.persistedStatus`、`GeneratedSectionLifecycle` 各自更新（[1760-1761](src/main/java/com/maxy/section/SectionRuntime.java#L1760-L1761)、[1894-1908](src/main/java/com/maxy/section/SectionRuntime.java#L1894-L1908)、[1911-1927](src/main/java/com/maxy/section/SectionRuntime.java#L1911-L1927)），与 design 4.3 “holder 唯一权威”（[design.md:142](docs/design.md#L142)）不一致。修复：以 holder 为唯一写者，`SectionData.status` 派生或加 invariant 断言。
3. **`SectionAccess.getStatus()` 固定 FULL**（[VanillaSectionAccess.java:22-24](src/main/java/com/maxy/section/VanillaSectionAccess.java#L22-L24)）：要么返回真实 status，要么删掉这个方法；加 store/holder status 一致性断言。
4. **cap/guard 门禁诚实化**：`columnGuardHits` 不是实际计数，而是硬编码 0（[SectionRuntime.java:2299-2304](src/main/java/com/maxy/section/SectionRuntime.java#L2299-L2304)），`activeByChunk` 也没有 cap。要么实现真实 cap 并计数，要么删掉这个字段和“guardHits 可 > 0”的文档/断言，避免把空断言当成 gate。

这四项与 scaling 主路径无关，但会直接影响 P3 的正确性和 gate 可信度，应该先做。

### P1：切断 vanilla 整列 section I/O（3-5 天）

- 拦截 `ChunkSerializer.write`：只写 column metadata（heightmap、structure、biome、attachments），不写全部 section 的 `block_states`/light；section payload 只走 `SectionStore`。
- 拦截/接管 `ChunkSerializer.read`：为 chunk 创建空 section 占位，active section 从 `SectionStore` 按需加载；不要在 read 阶段解析整列 section。
- 保留 column 元数据兼容：heightmap/structure/biome 仍要能被 vanilla/mod 读取；biome 可按 section 保留或移到 `ColumnStore` 的显式元数据。
- 明确 crash/restart 顺序：先写 section 文件，再写 column metadata；启动时校验 manifest，避免双份数据不一致。

Gate：静态/字节级证据证明 `ChunkSerializer` 不再读/写所有 section（region 文件无 section payload，或 only metadata）；chunk load 不分配/解析整列 `LevelChunkSection`；active section 从 `SectionStore` 按需加载；重启后内容一致；无 SectionStore/region 双写。计数器仅作 smoke。

### P2：SectionStore/SectionData 成为生命周期索引，LevelChunkSection 降为 view（1-2 周）

- `SectionData` 持有 loaded section 的规范对象；`LevelChunkSection[]` 只在 materialize 时安装、dematerialize 时移除。
- 增加 per-chunk 索引：holders、materialized sections、generated feature sections；`SectionMap` 目前没有 byChunk index，需要补。
- 把 `onChunkLoad`/`onChunkUnload`/`capture`/`release`/`snapshot` 全部改为迭代索引，不再迭代 H。
- `extractInactiveSections` 只处理“已 materialized 但不在 data level”的集合；这只有在 P1 之后才有意义，因为 P1 之前加载时所有 section 都已物化。
- `SectionTicks.capture` / `extractBlockEntities` 改为“一次列扫描 + 按 section 分桶”，避免 O(M × C)。

Gate：静态扫描 0 个非白名单违规；`LoadedSectionSet` guard 证明 lifecycle 路径只访问 loaded/materialized 集合；freecam/strict view、persist/restart、tick/entity/BE/light 测试全绿；`SectionStore.getByChunk` 不再只是 save 路径使用。P0 计数器只作趋势参考。

### P3：网络 section 路径（1-2 周，可与 P2 并行）

- 短期：绕过 vanilla `ClientboundLevelChunkPacketData` 的全列构造，直接构造只含 changed section 的 buffer + mask；保留现有客户端 `replaceWithPacketData` 兼容。
- 中期：section 级 packet（standalone 模式），避免每个 chunk 一次 full packet；Sodium/Iris compat 模式保留 air proxy 例外。
- 合并 tick 内同一 chunk 的 section 变更（H3 Phase 3 已有基础），但注意垂直移动的“一 chunk 一 section”场景不会被合并收益。

Gate：H3b vertical p95/p99 明显下降；客户端 light/section 状态与 server 一致；Sodium/Iris 手工验收不退化。

### P4：把天空光拉回 design 7.1 的 per-column 模型（3-5 天，可与 P2/P3 并行）

这不是“可选优化”，而是当前代码超出了 design 7.1 的显式例外：

- 删除 steady-state `flushSkyLightChunk` 里的无条件 `propagateLightSources`（[SectionRuntime.java:3170](src/main/java/com/maxy/section/SectionRuntime.java#L3170)）；整 chunk propagate 只在 chunk 首次 light 初始化时跑一次。常规 section 载入/卸载按 design 7.1 对 dirty column 调 `checkBlock`，由 `updateSourcesInColumn` 传播。
- 把 `SectionSkyLightSources.update`（[110-115](src/main/java/com/maxy/section/SectionSkyLightSources.java#L110-L115)）改成 vanilla 风格的 early-out + edge-local 更新；只有 source 边界消失时才向下搜索，且只搜索 loaded section。
- `recomputeColumn` 改成迭代 `loadedSections` 的 set bits（或维护 `lowestLoadedSectionY`），不再从 `highestLoadedSectionY` 递减到 `minSection` 逐 ID 跳过。
- `hasMissingSkyLightData`/`snapshotLoadedSections` 改用增量 loaded BitSet 或 `store.getByChunk`，去掉每 tick O(H)。
- 如果最终仍要改变 design 7.1 的“column 级更新是例外”表述，必须先修订 design，不能在实现里静默扩大例外。

Gate：静态扫描 0 个非白名单违规；运行时 guard 断言 light recompute 只访问 loaded set；单 section 载入/卸载不增加 `propagateLightSourcesCalls`（首次 init 除外）；现有 sky/block light 测试和 `/maxy lightscan` 结果不变。1024/2048 计数只作 smoke，不作通过条件。

### P5：契约与 column metadata 分离（P5/P6 再评估）

- `SectionAccess` 的 status 语义在 P0.5 先修；data handle/默认 accessor 只在有真实调用方时加。
- `ColumnStore` 独立 metadata store 是 P4 standalone 的前置，不是 P1/P2/P3 的 blocker；不要现在做 big-bang。

### P6：契约回归 + 性能 smoke（非 gate）

- 静态扫描白名单不增加；所有新增代码不得出现 C1-C4 违规。
- 运行时 guard 测试：任何 column 级操作一旦访问未加载 section，测试失败（不是靠计时）。
- 现有 P1/P2 gate（单测/GameTest/selftest/persist/loadtest）全绿。
- 可选：384 / 1024 / 2048、相同 active section 数、相同 seed 的计数器和 wall-clock，仅作为 smoke/趋势记录，不作为批准条件。
- 把 `MaxYGameTests` 的 `maxPerColumn < sectionsCount` 改成精确窗口断言（例如 `== 2*radiusY+1`），并保留 `maxPerColumn` 作为辅助。

## 8. 不建议现在做的事

- **不要先做 store 权威化大重构**：在 vanilla 仍整列读写的前提下，它不会改变 H 成本，只会增加回归面。
- **不要把“稀疏化天空光”理解成重写 block 扫描**：block 扫描本来只扫 loaded section；真正要修的是 `propagateLightSources` 整块 flush、per-block 整列 update、以及未加载 ID 遍历。
- **不要移除 `NO_COLUMN`**：P3 明确要求缺列 defer，不强制加载 column。
- **不要重做 SectionHolder/SectionAccess 契约**：现有 future/status 足够 P3；只修 status 语义和小 accessor。
- **不要现在做独立 ColumnStore**：facade 已存在，P3 用 loaded column 是设计选择。

## 9. 契约验证与性能 smoke

### 9.0 主 gate：静态扫描 + 运行时 guard

- 静态扫描：P0 的 `checkSectionContract` 对生产代码零非白名单违规；白名单只减不增。
- 运行时 guard：给 `LoadedSectionSet`/`SectionView` 加 debug 断言——一旦 column 级迭代访问未加载 section，直接抛异常/测试失败。这不是性能断言，是语义断言。
- 代码审查检查项：新增的 `getSectionsCount()`/`getSections()`/`min..max`/`snapshotLoadedSections`/`new LevelChunkSection[` 是否落在 `@VanillaCompat` 内；外部兼容调用是否被内部逻辑复用。

### 9.1 计数器（可选 smoke）

以下计数器只用于趋势记录，不作为 gate；如果实现，默认关闭或用 debug flag 控制：

- `columnSectionScanCount`：`for sectionY in min..max` / `for index < sectionsCount` 每次 +1；
- `snapshotSectionScanCount`：`snapshotLoadedSections` 调用与迭代数；
- `savedSectionCount` / `savedSectionBytes`：vanilla 保存与 `SectionStore.save` 分开计；
- `networkSectionCount` / `networkSectionBytes`：packet 构造与发送分开计；
- `skyLightScannedBlocks`：已有；再加 `lightSectionScans` / `propagateLightSourcesCalls`，区分 block 扫描和整段/flush 扫描。

### 9.2 多高度 smoke（可选）

当前 GameTest 实际在 384 高度；`maxy:maxy_tall`（1024）只注册未实例化。若要做 smoke，新增/启用：

- `data/maxy/dimension_type/maxy_tall_2048.json`（height 2048, min_y -64, logical_height 2048）；
- `data/maxy/dimension/maxy_tall_2048.json`（同 seed/generator）。
- 让 `MaxYGameTests` 通过 `server.getLevel(TALL_DIMENSION)` 真正加载 1024 世界；若 GameTestServer 不加载自定义维度，则改用专用集成测试入口，不能只断言 registry。

GameTest：

```text
sameActiveWindowAcrossHeights:
  for height in {384, 1024, 2048}:
    load column at fixed chunk
    activate exactly 5 sections around y=64
    record counters for onChunkLoad, onChunkUnload, save, one section update, one light flush
  assert counters(384) == counters(1024) == counters(2048)
```

### 9.3 精确窗口断言

把：

```java
proof.maxActiveSectionsPerColumn() < sectionsCount
```

改成：

```java
proof.maxActiveSectionsPerColumn() == 2 * min(viewRadius, maxVerticalRadius) + 1
```

并增加：

- 单 view 的精确窗口（radius 2 → 5，radius 3 → 7），而不是从 `sectionsCount` 推导；
- multi-view cap 测试：每个 section Y 一个 view，断言 `maxPerColumn == sectionsCount` 且 `columnsAtCapacity` 正确；如果没有 cap，就不要保留 `columnGuardHits` 字段；
- 单 section materialize/dematerialize 不触发 `columnSectionScanCount` 增长；
- 单 section 网络更新只序列化 1 个 section（`networkSectionCount == 1`）；
- 单 section 保存只写 1 个 section 文件（`savedSectionCount == 1`）；
- 空列加载后 `savedSectionCount == 0`（column metadata 除外）；
- 单 section 载入/卸载不增加 `propagateLightSourcesCalls`（只允许首次 chunk light init 增加）。

## 10. 决策建议

建议批准：

1. **P0 + P0.5 立即做**（代码契约、静态门禁、正确性修复 + cap 门禁诚实化）；
2. **P1 作为下一个 gate**（切断 vanilla 整列 section I/O + 双份持久化）；
3. **P4 光照越界修复与 P2/P3 并行**（它不是可选优化，而是 design 7.1 之外的实现偏差）；
4. P2/P3 按契约违规清单排期；P5 契约/metadata 暂不启动；P6 性能 smoke 只做趋势记录。

不建议按原审计的 1→7 顺序直接执行；其中第 2 步已有一半、第 3 步方向对但理由错、第 5/6/7 步不是当前 blocker，而真正的第 0 步（vanilla I/O）缺失。性能不再是验收依据：即使 2048 测不出差异，C1-C4 违规仍然必须修。
