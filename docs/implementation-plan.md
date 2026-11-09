# MaxY 实施拆分与验收计划

> **非规范/派生状态，目标以 `docs/design.md` 与 `docs/readme.txt` 为准。** 本文是项目管理用的施工图，不替代设计文档，也不构成设计验收。

**最终状态（2026-11-08，取代下文旧 current-state 段落）**：D4/P1-P2 功能实现完成并获准纳入主线；最终独立审计 **PASS WITH RISKS**，剩余风险不阻塞 D4 关闭。当前架构：`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表，BFS 止于 `FULL_SECTION_LEVEL`，level 34..44 无 holder 行；source loss demote/dematerialize/recycle；view/entity/block simulation 为 `33/31/32`；ACCESS 为 100 tick bounded lease。证据：115/115 单元测试、70/70 GameTest、客户端 autotest `PASS_WITH_WARNINGS` failures=0、`verifyProblems=0`、`restoreDrift=0`；`ChunkHolderMixin` 将增量 light packet 发给所有 tracking 玩家，目标 `(54,-29,46)` client/server sky 均为 `0`。Sodium/Iris 已通过用户游戏内初步验收，不声称 P4 standalone 已完成。H3 最新：view18 static p50 9.320 / p95 15.567 / p99 21.590ms；horizontal p50 22.878 / p95 53.720 / p99 64.379ms；vertical p50 36.225 / p95 88.083 / p99 146.002ms；H3b vertical 尾延迟为已接受残余，P3/P4 仍冻结/延后。下文 2026-11-07 及更早段落保留为历史。

本文件只决定先后顺序、文件归属和验收方式。所有实现必须服从 `design.md` 的约束；当前分支 `d4-unified-holder` 从 `1aea640 Archive: D3 masked chunk sync` 开始，D4 实现位于当前未提交工作区。`design.md` 4.3 已选定严格原版结构（方案 A），4.4 规定 D4 稀疏 source-row 结构；D4/P1-P2 已实现（见 `docs/d4-implementation-record.md`），失败候选已归档于 `ac3ed20`（分支 `archive/d4-failed-candidate`）。最终独立审计 `docs/d4-audit-report.md` 为 **PASS WITH RISKS**：functional D4/P1-P2 sparse source-row 合同通过，115/115 单元测试、66/66 GameTest。**2026-11-07 sparse source-row addendum（取代旧 unified/full-ring 与“性能未测量”表述）**：`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止；level 34..44 不创建 holder 行；source ticket 消失后 demote/dematerialize 并回收；存在真实玩家在线时 strict-view gate 生效，允许 vanilla forced chunk。Freecam 为纯客户端功能；严格 autotest 在偏移 -4/+4/+6/+8/+12 无服务端 holder/ticket/materialization，-3..+3 loaded/active；客户端 autotest `PASS_WITH_WARNINGS` failures=0 warnings=1、`verifyProblems=0`；idle `viewDistance=3` 稳定后 p50 2.758ms / p95 4.102ms / p99 5.756ms，rested holders=343/storeSections=343。剩余风险包括 Sodium/Iris 运行时、P3/P4、view-movement/larger-distance/write-heavy 性能、block-entity/inventory persistence、same-tick chunk churn、`Can't keep up!`、`computedPositions`、design 13/14、残留 processUnloads 重入、pinned-row 扫描成本和覆盖缺口。D4 不是最终完成。

## 1. 交付策略

- 先做可编译、可运行、可测试的垂直切片，再逐层替换原版整列路径。
- 任何阶段都不得用“整列生成后切一刀”冒充 section 生成。
- P0/P1 先建立契约、section 生命周期骨架、稀疏容器和调试工具；P2/P3/P4 在骨架上替换真实数据/生成/网络路径。
- 每个阶段必须有独立验收：编译、单元测试、GameTest/服务端冒烟、对照 `design.md` 的验收标准。
- 所有新行为默认带配置开关，便于与原版行为 A/B 对照。

## 2. 里程碑与文件归属

### M0 基础工程（子线程 A）

- `src/main/resources/maxy.mixins.json`
- `src/main/resources/META-INF/accesstransformer.cfg`（仅在确实需要时添加）
- `src/main/templates/META-INF/neoforge.mods.toml`：启用 `[[mixins]]`，必要时启用 AT
- `src/main/resources/data/maxy/dimension_type/maxy_tall.json`
- `src/main/resources/data/maxy/dimension/maxy_tall.json`
- `build.gradle`：JUnit 5 测试依赖与 `useJUnitPlatform()`；不改变现有运行配置
- 一个最小的 mixin 冒烟测试（只验证 mixin 加载链路，不承载业务）

验收：
- `gradlew.bat build` 成功。
- `gradlew.bat test` 可执行（即使暂时没有测试）。
- 维度 `maxy:maxy_tall` 可在服务端加载，minY=-64、height=1024。

### M1 契约层（子线程 B）

- `com.maxy.section.SectionStatus`
- `com.maxy.section.FullSectionStatus`
- `com.maxy.section.SectionLevel`
- `com.maxy.section.SectionPosKey`
- `com.maxy.section.SectionResult`
- `com.maxy.Config`：加入 section 生命周期、调试开关；激活范围直接跟随游戏 chunk 加载范围（view distance），不提供自定义半径；保留原模板配置或明确删除模板项
- `src/test/java/com/maxy/section/*Test.java`

验收：
- 纯逻辑 JUnit 覆盖状态顺序、ticket level 边界、SectionPos 距离/打包、Result 语义。
- `SectionStatus` 的顺序与 `ChunkStatus` 逐项一致；`FullSectionStatus` 使用显式 rank，避免 ordinal 陷阱。
- `SectionLevel.MAX_LEVEL < 254`（`DynamicGraphMinFixedPoint` 限制）。

### M2 section 生命周期骨架（子线程 C）

- `com.maxy.section.SectionHolder`
- `com.maxy.section.SectionMap`
- `com.maxy.section.SectionDistanceManager`（优先复用原版 `SectionTracker` 的 3D 26 邻域传播）
- `com.maxy.section.SectionTrackingView`（3D 盒增量）
- `com.maxy.section.SectionStore` / `SectionData`
- `com.maxy.section.SectionAccess`
- 对应 JUnit：3D ticket 传播、holder 提升/降级、tracking view difference、store 稀疏性

验收：
- 不依赖 Minecraft 客户端；纯服务端逻辑可测。
- ticket 传播结果与“到最近 ticket 的 3D 切比雪夫距离”一致。
- 增加高度只增加数据条目，不增加单个 section 的固定成本。

当前状态：D4 已按 design 4.4 实现稀疏 source-row holder 并关闭；`SectionMap` 是唯一 holder 表，`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止。`SectionRuntime.activeCounts`/`activeByChunk` 是增量派生缓存。最终独立审计为 PASS WITH RISKS；H3a/H3b view18 性能证据已补齐，Sodium/Iris 已通过游戏内初步验收，P3/P4 仍未完成。

### M3 运行时接入与工具（子线程 D）

- `com.maxy.section.SectionRuntime`：每 `ServerLevel` 聚合根，事件驱动
- `com.maxy.mixin.ChunkMapMixin` / `ServerLevelMixin` / `MinecraftServerMixin`（只做镜像、统计、稀疏 tick 门控；不伪造生成）
- `com.maxy.section.facade.ColumnFacade`（先做只读 facade 骨架，不替换 `LevelChunk.sections` 字段类型）
- `com.maxy.command.MaxYCommands`：`/maxy sections status|dump|verify`、`/maxy dim`
- `com.maxy.client.MaxYClientEvents`：自由相机、section 边界调试渲染、HUD 统计
- 对应 GameTest/服务端冒烟

验收：
- `/maxy sections status` 能显示 column/section/holder 数量与 tick 预算。
- 玩家移动时激活 section 集合变化；`/maxy sections verify` 无泄漏。
- 自由相机可观察未激活 section；调试渲染只画已激活/未激活边界，不改变加载语义。
- `runGameTestServer` 通过。

### M4 实体与存储（覆盖层部分完成，设计级归入 R3）

- `SectionStore` 独立持久化和 section 级实体/方块实体/计划刻/随机刻/光照采集/恢复已可运行。
- `PersistentEntitySectionManager`/`SectionEntityBridge`/`SectionTicks` 仍主要依赖 column 容器/管理器，尚未由 holder full status 驱动。
- 验收：实体卸载/重载无丢失、无重复；方块实体/计划刻/随机刻随 section 启停。该验收当前只覆盖覆盖层，R3 再补 full status 驱动。

### M5 3D 生成（后续，P3 仍冻结）

- `SectionStatus`/`SectionStep`/`SectionPyramid`/`SectionGenerationTask`
- column 级 `STRUCTURE_STARTS`/`STRUCTURE_REFERENCES`/`BIOMES`
- section 级 `NOISE`/`SURFACE`/`CARVERS`/`FEATURES`/`LIGHT`/`SPAWN`/`FULL`
- 3D 依赖半径、写半径、结构 bounding box、feature 垂直写半径
- 验收：不同生成顺序结果一致；原版地形同 seed 一致；每个 section 完整走阶段。

### M6 客户端与网络（当前 air proxy，standalone 后续）

- 当前：design 9.1 Sodium/Iris 兼容模式；客户端保留 column facade，未加载 section 用空 `LevelChunkSection` 占位（air proxy），不实现 section-absent 渲染。
- 后续：design 9.2 standalone section-first 模式；section 包、section 卸载、`ClientSectionCache`、垂直窗口/稀疏 `RenderSection`、实体/方块实体 section 同步。
- 验收：air proxy 模式验收 column facade + 空占位 + Sodium/Iris 可用；standalone 模式才要求客户端只处理收到的 section、不分配总高度数组。两者不能混用结论。

### M7 全量验收（子线程 I）

- 1024 vs 2048 成本对比
- 生成顺序确定性
- 原版地形对照
- 实体卸载/重载
- 常见世界生成 mod 兼容
- 对照 `design.md` 第 12 节逐条验收

## 3. D4 与 R1-R4 服务端权威化拆分（D4 已实现，最终审计 PASS WITH RISKS）

`design.md` 4.3 已选定严格原版结构（方案 A），4.4 规定 D4 稀疏 source-row 结构；旧“严格原版 vs 轻量覆写对比”不再作为当前门禁。D4 按 `docs/d4-section-holder-table.md` 实现并关闭（见 `docs/d4-implementation-record.md`）；最终独立审计为 PASS WITH RISKS，functional sparse source-row 合同通过，H3a/H3b view18 性能证据已补齐，Sodium/Iris 已通过游戏内初步验收，P3/P4 仍未完成。

### D4：稀疏 section holder 表（已实现；最终审计 PASS WITH RISKS）

- `SectionMap` 是唯一 holder 表，只有 source 位置创建 `SectionHolder` 行；`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，不保存第二套 holder 索引；`updatingSections`/`visibleSections`/`pendingUnloads` 三套 holder 索引已移除。
- BFS 在 `FULL_SECTION_LEVEL` 停止；level 34..44 不创建 holder 行；只有 level <= `FULL_SECTION_LEVEL`（33）且 column 已加载的 source section 才物化。
- source ticket 消失后 holder demote 到 `MAX_LEVEL + 1`、dematerialize 为空壳并回收；存在引用/生成 future 时保留行。存在真实玩家在线时 strict-view gate 生效，允许 vanilla forced chunk。
- ACCESS 为 100 tick 有界 lease，真实访问刷新，不得永久 pin。
- 实现与测试见 `docs/d4-implementation-record.md`；最终独立审计为 PASS WITH RISKS，functional 合同通过；D4 已关闭，性能残余和 P3/P4 继续跟踪。

### R1：SectionMap/SectionHolder/SectionDistanceManager 权威化（由 D4 具体化）

- 让 `SectionMap`/`SectionHolder`/`SectionDistanceManager` 成为 ticket、加载、full status 的唯一权威。
- `SectionRuntime.activeCounts`/`activeByChunk` 降级为统计或删除。
- 验收：holder/ticket/full status 驱动 active 集合；测试不再以 `activeCounts` 作为状态断言。

### R2：删除 DormantSectionHolder/read-through 临时层

- 删除 BitSet + read-through；需要未加载 section 时通过 `SectionMap.ensureSection(pos, FULL)` load-on-access。
- 保留 design 10.2 的 `getSections()` dense 空占位，不恢复整列物化接口。
- 验收：生产代码零 `DormantSectionHolder`/read-through 分支；空占位不物化；无 holder 访问会按需加载。

### R3：tick/entity/BE/light 由 full status 驱动

- `SectionTicks`/`SectionEntityBridge`/`ServerLevelMixin` 改由 `SectionHolder`/`FullSectionStatus` 驱动。
- 实现 design 7.1：column 天空光 + chunk-like block light，卸载移除/重载恢复，活动 section 变化触发 column 光照更新。
- 验收：entity/BE/tick/light 随 full status 正确启停，卸载/重载无丢失/重复。

### R4：设计验收与后续兼容验证

- D4 结构已由 design 4.3/4.4 决定，不再需要严格原版/轻量覆写模型对比；Sodium/Iris 已通过游戏内初步验收，H3a/H3b view18 性能证据已补齐，mod 兼容和 1024 确定性继续验收。
- 按 design 9 评估 air proxy/standalone 两模式；按 design 12 逐条验收。
- 验收：D4 证据 + 测试证据已满足 D4 关闭；design 12 映射和 P4 仍需后续完成，不能把 D4 关闭读成完整设计级生命周期完成。

## 4. 关键接口约定

- `SectionStatus` 不是注册表对象；状态序列与 `ChunkStatus` 一致，索引 0..11。
- `FullSectionStatus`：`INACCESSIBLE < FULL < BLOCK_TICKING < ENTITY_TICKING`，用显式 rank。
- `SectionLevel` 数值镜像 `ChunkLevel`，但依赖关系以后由 `SectionPyramid` 提供；P1 先使用固定 `MAX_LEVEL`。
- `SectionPosKey` 必须与 `net.minecraft.core.SectionPos` 的位布局一致：x 22 位、y 20 位、z 22 位，均带符号。
- 内部代码只使用 `SectionAccess`/`SectionStore` 的稀疏接口，不调用 `LevelChunk.getSections()`；`getSections()` 按 design 10.2 返回原版 dense 数组，未加载位置用空 `LevelChunkSection` 占位，不整列物化。
- D4 已实现：`SectionMap` 是唯一 holder 表，`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level；`SectionRuntime.activeCounts`/`activeByChunk` 是增量派生缓存；最终独立审计为 PASS WITH RISKS。
- `SectionTicketType.ACCESS` timeout 当前为 100 tick 有界 lease（见 `docs/d4-section-holder-table.md` 3.4）；R5 已补字面值测试。
- 当前工作区未发现 `DormantSectionHolder`/read-through 符号；未物化 section 访问走 `SectionMap` load-on-access。
- 所有 mixin 注入点必须检查配置开关；关闭时行为与 vanilla 等价。
- 不修改 `BlockPos`/`SectionPos` 打包；demo 高度 1024 在合法范围内。

## 5. 验证命令

- 编译：`.\gradlew.bat compileJava`
- 单元测试：`.\gradlew.bat test`
- 构建：`.\gradlew.bat build`
- GameTest：`.\gradlew.bat runGameTestServer`
- 服务端冒烟：`.\gradlew.bat runServer`（用命令/日志验证后停止）
- 客户端：`.\gradlew.bat runClient`（自由相机/调试渲染人工验收）

## 6. 当前明确不做的伪实现

- 不把整列 `LevelChunk` 简单切块后宣称 section 生成。
- 不在 P1 替换 `LevelChunk.sections` 的字段类型（Java 不允许改字段类型；稀疏化落在访问接口和遍历点）。
- 不在 P1 改网络协议；P1 的客户端工具只观察，不改变收发语义。
- 不在 P1 改实体管理器的 key；P2 再按 `design.md` 第 6 节改造。
## P1/P2 Closure (2026-11-09)

P1/P2 gate is closed. Evidence: 111/111 unit tests; 74/74 GameTests; client autotest PASS_WITH_WARNINGS failures=0 verifyProblems=0; /maxy selftest 26 passed / 0 failed; persisttest setup -> restart -> check PASS; loadtest 500 PASS. Sodium/Iris compatibility is manual-only initial in-game acceptance and is not part of the automated gate; no P4/standalone claim. P3 is next; P4/P5 and H3 residuals remain. Historical sections above are retained.
