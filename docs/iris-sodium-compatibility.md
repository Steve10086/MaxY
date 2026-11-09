# MaxY section-first 与 Iris + Sodium 兼容性报告

> **非规范/派生方案，目标以 `docs/design.md` 与 `docs/readme.txt` 为准。** 本文分析的是目标兼容路径和候选方案，不是当前实现状态。

日期：2026-11-02

目标栈：NeoForge 21.1.265 / Minecraft 1.21.1 / Sodium 0.8.13 / Iris 1.8.14-beta.1

适用范围：`docs/design.md` 9.1 Sodium/Iris 兼容模式与 9.2 standalone section-first 模式。

**最终状态（2026-11-08，取代下文旧 current-state 段落）**：D4/P1-P2 功能实现完成并获准纳入主线，最终独立审计为 **PASS WITH RISKS**，剩余风险不阻塞 D4 关闭。当前架构：`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表，BFS 止于 `FULL_SECTION_LEVEL`，level 34..44 无 holder 行；source loss demote/dematerialize/recycle；view/entity/block simulation 为 `33/31/32`；ACCESS 为 100 tick bounded lease。证据：115/115 单元测试、70/70 GameTest、客户端 autotest `PASS_WITH_WARNINGS` failures=0、`verifyProblems=0`、`restoreDrift=0`。**Sodium/Iris 已通过用户游戏内初步验收**；方案 A（air proxy）是当前兼容路径，不声称 P4 standalone section-absent 渲染完成。H3 最新：view18 static p50 9.320 / p95 15.567 / p99 21.590ms；horizontal p50 22.878 / p95 53.720 / p99 64.379ms；vertical p50 36.225 / p95 88.083 / p99 146.002ms；H3b vertical 尾延迟为已接受残余，P3/P4 仍冻结/延后。下文 2026-11-02 至 2026-11-07 的兼容性分析保留为历史。

## 1. 结论

- **计划原文**（自定义 `ClientSectionCache`、section-aware `ViewArea`/`SectionOcclusionGraph`/`RenderSection`，dormant section 在渲染上按“不存在”处理）→ **基本不兼容 Iris + Sodium**；这是 design 9.2 standalone 模式，不是 Sodium/Iris 兼容模式。
- **目标兼容路径：服务端 section-first + 客户端保留 column facade，dormant section 用空 section 占位** → **需要适配层，可以保留 Iris/Sodium 和 shader**；对应当前 design 9.1。
- **如果必须让 dormant section 从 Sodium 渲染图中真正移除** → 需要内部桥接 Sodium `RenderSectionManager`（高风险、版本锁定），或 fork/放弃 Sodium 渲染。

## 2. 版本矩阵

| 组件 | 1.21.1 版本 | 说明 |
|---|---|---|
| Sodium | 0.8.13 | NeoForge 依赖 `[21.1.82,)`，21.1.265 在范围内 |
| Iris | 1.8.14-beta.1 | 官方 NeoForge 支持；源码编译基线 Sodium 0.8.12-beta.1 / NeoForge 21.1.229，需实测 0.8.13 + 21.1.265 |
| Sodium Extra | 0.9.5 | 可选；1.21.1 构建直接使用 Sodium 0.8.13 + NeoForge 21.1.265 |
| Indium | 1.0.35 | 只面向 Sodium 0.5.11；Sodium 0.6+ 已内置 FRAPI，不应安装 |
| Embeddium | 1.0.15 | 基于旧 Sodium 0.5.x；Iris 1.8 明确不兼容 |
| Oculus | 最高 1.20.1 | 没有 1.21.1 构建 |

推荐实测组合：**NeoForge 21.1.265 + Sodium 0.8.13 + Iris 1.8.14-beta.1（Sodium Extra 0.9.5 可选）**。

## 3. Sodium 的渲染架构

Sodium 不是简单替换同名类，而是用 Mixin `@Overwrite` 接管 `LevelRenderer` 地形入口：

- `LevelRenderer.setupRender/renderSectionLayer/setSectionDirty/...` → `SodiumWorldRenderer`。
- 地形使用 `RenderSectionManager` + `RenderRegionManager` + `Viewport` + `OcclusionCuller`；vanilla `ViewArea`/`SectionOcclusionGraph`/`SectionRenderDispatcher` 不参与。
- `RenderSectionManager.onChunkAdded` 遍历整列 Y，`onSectionAdded` 直接 `chunk.getSections()[index]`，要求元素非 null；dormant 可以是空 `LevelChunkSection`，但不能是 null 或从数组移除。
- `ChunkTracker` 只认 column 级 block data/light data 事件；没有 per-SectionPos 的 add/remove 网络事件。
- Sodium 公开 API 没有 section 生命周期/渲染接入点；`sodium-options.json` 也没有 section 缓存入口。

因此：

- 自定义 `ClientSectionCache` 如果绕过 `LevelChunk.sections` 或把 dormant section 移除，Sodium 会看不到或 NPE。
- 自定义 section 包/卸载包不会自动更新 Sodium 的 `RenderSection` 集合。
- 用 `ClientboundForgetLevelChunkPacket` 表示单 section 卸载会让 Sodium 删除整个 column。

## 4. Iris 的 shader 管线

Iris 1.21.1 依赖 Sodium，并用内部 Mixin 接入：

- `MixinSodiumWorldRenderer`、`MixinRenderSectionManager`、`MixinRenderSectionManagerShadow`、`MixinShaderChunkRenderer`、`MixinChunkMeshBuildTask` 等，`defaultRequire: 1`。
- Shadow pass 通过 `LevelRenderer.invokeSetupRender/invokeRenderSectionLayer` 进入 Sodium，并使用 Sodium 的 render list / `RenderSection` / `iterateVisibleBlockEntities`。
- 自定义 section 渲染器如果不走 Sodium 的 `RenderSectionManager`，不会被 Iris 的 shadow/translucent/cutout pass 自动看到；半透明排序和 shadow 也需要自己接。
- 修改 Sodium 的 `onSectionAdded/onSectionRemoved` 语义可能让 Iris shadow 列表更新错位或 mixin apply 失败。

## 5. 可选方案

### 方案 A（目标兼容路径，稳定）：保留 Sodium 渲染权威，dormant 用空 section 占位

- 对应 `docs/design.md` 9.1。
- 不替换 `LevelRenderer`/`SectionRenderDispatcher`/`ViewArea`/`SectionOcclusionGraph`。
- 客户端 `LevelChunkSection[]` 保持 dense、非 null：
  - active section：真实数据；
  - dormant section：空 `LevelChunkSection`；
  - 永不 null、不删除槽位。
- 收到 section 数据：写回 `sections[index]` + `setSectionDirtyWithNeighbors`。
- 收到 section 卸载：替换为空 section + dirty；不发整列 forget。
- 保留 vanilla chunk/light 包或 Sodium `ChunkTracker` 所需事件。

优点：Iris/Sodium 自动兼容；当前 `SectionClientHandler` 的 air proxy 接近这一行为。

代价：客户端 Sodium 仍按整列高度分配 `RenderSection`，渲染侧没有实现高度解耦；dormant 视觉上是空气而非“不存在”。这是**目标方案**，不代表服务端 section 生命周期已完成。

### 方案 B（高风险）：桥接 Sodium `RenderSectionManager`

- 通过 accessor 取得 `RenderSectionManager`，section 休眠调用 `onSectionRemoved(x,y,z)`，激活调用 `onSectionAdded(x,y,z)`。
- 需要保证 `LevelChunkSection` 非 null、主渲染线程执行、`markGraphDirty`、shadow 列表更新。
- 优点：更接近“section 不存在”，空 region 可回收。
- 风险：内部 API 非稳定，Sodium 0.8.14+/0.9 可能改签名；Iris shadow/半透明/邻接图需要重点回归；加载时仍会先整列创建再移除。

### 方案 C（双模式）

- Sodium/Iris 兼容模式：方案 A，Iris/Sodium 可用。
- Standalone section-first 模式：不装 Sodium/Iris 时使用真正 sparse section 渲染。
- 启动时检测 Sodium/Iris，自动选择兼容模式并提示。

### 方案 D（不推荐）

完全自定义 section 渲染器绕过 Sodium：需要自己实现 section 编译、可见性、半透明排序、Iris shadow/program/uniform/pass 集成，实际等于 fork Sodium/Iris。

## 6. 建议

1. 以方案 A 作为 **design 9.1 目标兼容路径**：服务端 section-first，客户端 column facade + 空 section 占位。D4/P1-P2 已关闭，Sodium/Iris 已通过用户游戏内初步验收；本次验收覆盖 air proxy + shader 初步运行，不声称 P4 standalone section-absent 渲染完成。P3 仍冻结。
2. 方案 B 只作为实验开关，锁定 Sodium 0.8.13，不作为默认。
3. “客户端不分配总高度数组”只属于 design 9.2 standalone 模式，不是 Sodium/Iris 兼容模式的强制验收；如果要在兼容模式下实现，必须接受：
   - 放弃 Iris/Sodium 自定义渲染，或
   - 维护 Sodium/Iris 分支，或
   - 将该项标记为兼容模式的已知例外。
4. 测试矩阵：
   - 无 shader / Complementary / BSL；shadow、cutout、半透明、雾。
   - section 边界、上下 active/dormant、1024 高度边界。
   - Sodium Extra 选项。
   - F3 `RenderSection` 数量、内存、区块卸载/重载。
   - 方案 B 额外测试 shadow 闪烁、半透明排序、邻接面漏光。
5. 当前只实现 air proxy；游戏内初步验收已通过，但完整 P4/Sodium/Iris 兼容矩阵和 standalone section-absent 渲染仍未完成。

## 7. 参考

- Sodium Modrinth：https://modrinth.com/mod/sodium
- Sodium GitHub `1.21.1/stable`：https://github.com/CaffeineMC/sodium/tree/1.21.1/stable
- Sodium 0.8.13 commit：https://github.com/CaffeineMC/sodium/commit/272a4aa3792c5b06c5ec212a380779b103110a2a
- Iris Modrinth：https://modrinth.com/mod/iris
- Iris GitHub `1.21.1`：https://github.com/IrisShaders/Iris/tree/1.21.1
- Iris 1.8.14-beta.1 commit：https://github.com/IrisShaders/Iris/commit/12ea3bf16b39c0a70ec31dc9de1483c77bd3ccc3
- Sodium Extra：https://modrinth.com/mod/sodium-extra
## P1/P2 Closure (2026-11-09)

P1/P2 gate is closed. Evidence: 111/111 unit tests; 74/74 GameTests; client autotest PASS_WITH_WARNINGS failures=0 verifyProblems=0; /maxy selftest 26 passed / 0 failed; persisttest setup -> restart -> check PASS; loadtest 500 PASS. Sodium/Iris compatibility is manual-only initial in-game acceptance and is not part of the automated gate; no P4/standalone claim. P3 is next; P4/P5 and H3 residuals remain. Historical sections above are retained.
