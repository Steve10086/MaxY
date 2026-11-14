# P3-A0 完成报告（基础切片）

## 1. 范围说明

P3-A0 本轮落地的是**固定入口与列元数据的基础切片**，不是 P3-A0 的全量关闭。

已完成：

- 列级 2D 元数据对象与索引；
- 单一生成调度入口 `SectionGenerationDriver`；
- 运行时调度、取消、列可用通知全部经过 driver；
- 生成上下文从列元数据读取 surface height / surface biome，不再直接读 live section。

仍未完成、不能声称 A0 已关闭：

- `sectionGenerationEnabled` 双路径尚未删除；
- driver 还没有接到真实 `ChunkStatus` / worldgen 入口；
- 原版 generator 的可 override stage 方法还没有通过 section-bounded 入口调用；
- fresh column 的 column-stage 元数据生成还未实现。

因此当前状态应表述为：**P3-A0 基础切片完成，A0 验收门未关闭。**

## 2. ColumnMetadata / ColumnMetadataStore

新增：

- `ColumnMetadata`
- `ColumnMetadataStore`

`ColumnMetadata` 只保存：

- 16×16 surface height；
- 16×16 surface biome；
- min/max section。

不保存：

- `LevelChunkSection[]`；
- 任意 3D block / cave / feature 数据；
- 整列 block state；
- structure starts/references。

`SectionRuntime.getColumnMetadata(long)` 在首次请求时从 `ColumnStore` 生成快照，并按 column key 缓存；列卸载时删除。快照是懒生成的，避免在每个 chunk load 上无条件支付 256 列 height/biome 采样。

`VanillaColumnGenerationContext` 现在从 `ColumnMetadata` 读取 2D 值，`cachedEntryCount()` 仍只计算显式查询过的值。结构 starts/references 仍使用 live column 数据，直到 A1 的 column-stage 元数据生成落地。

## 3. SectionGenerationDriver

新增 `SectionGenerationDriver`，作为调度的唯一入口：

- `request`
- `tick`
- `cancel`
- `cancelColumn`
- `cancelAll`
- `notifyColumnAvailable`
- `scheduler()`（只读，供现有诊断/测试）

`SectionRuntime` 已移除直接的 `SectionGenerationScheduler` 字段，所有生产调用改为经过 driver。driver 不替换、不包装 generator 实例；它只持有现有 level 和 scheduler。

driver 的 stage runner 直接转发 `SectionRuntime::runScheduledGenerationStage`，没有新增 fallback。缺 column 时仍由现有生产 runner 返回 deferral，不会强加载 column。

## 4. 尝试过但未保留的 A1 内容

本轮曾尝试把 NOISE 阶段改为调用现有 generator 的 `fillFromNoise`，并给目标 facade 增加 section-bounded noise chunk。验证发现：

- 生成器 `fillFromNoise` 在 worker 上会通过 `Beardifier` 回调 `StructureManager`，与 server thread 互等，导致 GameTest 卡死；
- 在目标 facade 上缩小 height accessor 会改变 `NoiseSettings` 的 minY，存在把目标 section 的密度采样错位到 column 底部的风险；
- 这些属于 A1 的 `GeneratorStageInvoker` + section-bounded `WorldGenRegion` 工作，不应在 A0 混入。

因此该实验已完整回退。当前 NOISE 仍使用现有 `VanillaNoiseSectionSampler`，没有把未验证的 generator 调用路径留在代码里。

## 5. 配置与 fallback 边界

`SECTION_GENERATION_ENABLED` 仍存在，默认 `false`。它当前的作用是：

- 已可用 section 是否请求 P3 FEATURES 重生成；
- 缺失 section 仍会请求生成，不会因为该开关关闭而回退到 vanilla column 生成。

它不是 A0 目标中的“最终单一路径”。在真实 worldgen 入口接入之前直接删除它，会让 GameTest 的 flat generator 和普通加载路径被迫进入不支持的 P3 生成。因此本轮**没有删除**，并在报告里明确记为 A0 未关闭项；删除动作应在 A1 的固定生成入口落地时完成。

## 6. 验证

- `gradlew compileJava`：通过。
- `gradlew test`：通过。
- `gradlew check`：通过。
- `checkSectionContract`：`new=0 stale=0 tracked=12`。
- `gradlew runGameTestServer`：最终 132/132 required tests passed。

说明：本轮验证期间，`fullChunkPacketDoesNotDropPendingMaterialization` 和 `generatedSubFeaturesSectionDoesNotEnterLightOrNetworkPath` 各出现过一次时序失败；最终同一代码重跑 132/132 通过。这些用例依赖异步 light/network 顺序，当前测试套件仍有已知时序敏感性。最终 gate 使用的是通过的那次运行，但不应把相关测试描述为完全稳定。

## 7. 原版 API / 机制改动

**无。**

本轮没有新增 mixin、access transformer、packet、serializer 或注册表改动；没有替换 `ChunkGenerator` / `NoiseBasedChunkGenerator` 的类型、实例或 codec；没有改动 `docs/design.md` 或 README。

## 8. 下一步 A1

1. 把 `SectionGenerationDriver` 接到真实 worldgen/chunk status 入口；
2. 实现 `GeneratorStageInvoker`，调用现有 generator 的可 override 方法，不替换 generator 类；
3. 为 SURFACE / CARVERS / FEATURES 构造 section-bounded `WorldGenRegion`；
4. fresh column 的 column-stage 2D metadata 生成；
5. 删除 `sectionGenerationEnabled`，让支持生成器只有一条路径；
6. 把结构 starts/references 纳入 column metadata 刷新，而不是继续依赖 live chunk。
