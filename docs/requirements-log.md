# MaxY 需求与决策日志

> **非规范/一次性记录，目标以 `docs/design.md` 与 `docs/readme.txt` 为准。** 本文是历史需求/决策记录，不再作为目标或当前状态依据；其中部分条目已被 `9f27064` 的设计修订覆盖。

**最终状态（2026-11-08，取代下文旧 current-state 段落）**：D4/P1-P2 功能实现完成并获准纳入主线；最终独立审计 **PASS WITH RISKS**，剩余风险不阻塞 D4 关闭。当前架构：`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表，BFS 止于 `FULL_SECTION_LEVEL`，level 34..44 无 holder 行；source loss demote/dematerialize/recycle；view/entity/block simulation 为 `33/31/32`；ACCESS 为 100 tick bounded lease。证据：115/115 单元测试、70/70 GameTest、客户端 autotest `PASS_WITH_WARNINGS` failures=0、`verifyProblems=0`、`restoreDrift=0`；`ChunkHolderMixin` 将增量 light packet 发给所有 tracking 玩家，目标 `(54,-29,46)` client/server sky 均为 `0`。Sodium/Iris 已通过用户游戏内初步验收，不声称 P4 standalone 已完成。H3 最新：view18 static p50 9.320 / p95 15.567 / p99 21.590ms；horizontal p50 22.878 / p95 53.720 / p99 64.379ms；vertical p50 36.225 / p95 88.083 / p99 146.002ms；H3b vertical 尾延迟为已接受残余，P3/P4 仍冻结/延后。下文 D1-D7 决策记录保留为历史。

本文件只记录“用户确认的需求/范围变更/偏离”，不是设计目标本身。`9f27064` 曾修订 `design.md` 4.3/7.1/9/10.2/12/13/14。后续状态（2026-11-07）：`design.md` 4.3 已选定严格原版结构（方案 A），4.4 规定 D4 稀疏 source-row 结构；D3 已归档于 `1aea640`，失败的 D4 holder-ring 候选已归档于 `ac3ed20`（分支 `archive/d4-failed-candidate`），当前分支 `d4-unified-holder` 从 `1aea640` 开始。D4/P1-P2 稀疏 source-row 实现已在工作区完成（未提交，见 `docs/d4-implementation-record.md`）；最终独立审计 `docs/d4-audit-report.md` 为 **PASS WITH RISKS**：functional D4/P1-P2 sparse source-row 合同通过，独立证据 115/115 单元测试、66/66 GameTest。历史证据：审计时 113/65（修复前）、D4 前 106/63。
**2026-11-07 sparse source-row addendum（取代旧 unified/full-ring 与“性能未测量”表述）**：`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止；level 34..44 不创建 holder 行；source ticket 消失后 demote/dematerialize 并回收；存在真实玩家在线时 strict-view gate 生效，允许 vanilla forced chunk。Freecam 为纯客户端功能；严格 autotest 在偏移 -4/+4/+6/+8/+12 无服务端 holder/ticket/materialization，-3..+3 loaded/active；客户端 autotest `PASS_WITH_WARNINGS` failures=0 warnings=1、`verifyProblems=0`；idle `viewDistance=3` 稳定后 p50 2.758ms / p95 4.102ms / p99 5.756ms，rested holders=343/storeSections=343。剩余风险包括 Sodium/Iris 运行时、P3/P4、view-movement/larger-distance/write-heavy 性能、block-entity/inventory persistence、same-tick chunk churn、`Can't keep up!` 警告、`computedPositions` 簿记、`design.md` 13/14 过期（D4 范围外）、残留 `processUnloads` 重入、pinned-row 扫描成本和覆盖缺口。D4 不是最终完成；P3 仍冻结。本文 D1-D7 是需求决策编号，不是 D3/D4 工作流编号；其中“模型待对比/待决定”的表述为历史，以 `design.md` 4.3/4.4 为准。

## 0. 文档权威顺序（当前）

1. `docs/design.md` 与 `docs/readme.txt`：**唯一目标权威**。
2. 本文件：历史记录，只在明确标注“历史”时参考；与 design/readme 冲突时以 design/readme 为准。
3. 其他文档（implementation-plan、p0-p2-completion-plan、handover、technical-report、acceptance-checklist、ensemble-test-plan、iris-sodium-compatibility 等）：派生的实施/状态/分析文档，**不是目标状态**。

不再新增 `docs/status.md` 之类的状态文档；测试状态以 `run/logs/ensemble-test-report.txt` 和当前提交/代码为准。`documentation-audit.md` 是一次性历史审计，不是持续维护的状态文档。

## 1. 决策记录（历史）

### D1：服务端 section 必须走 chunk 级生命周期（2026-11-02）

- 来源：用户明确要求。
- 内容：section 必须使用与 `ChunkMap`/`ChunkHolder`/`DistanceManager`/`ChunkLevel`/`FullChunkStatus` 对应的完整结构；`SectionMap`/`SectionHolder`/`SectionDistanceManager` 必须是生命周期权威。
- 禁止：把 `dormant` 做成 BitSet + read-through 的混合产物；把 `activeCounts`/`activeByChunk` 当实际状态；用伪 future/伪 `SectionStatus` 冒充生命周期。
- 目标状态：没有 `SectionHolder` = 未加载；需要访问时通过 `SectionMap.ensureSection(pos, FULL)` load-on-access；neighbor/shape update 复用原版 `NeighborUpdater`，不自造 pending 队列。
- 当前状态：D4/P1-P2 稀疏 source-row holder 已完成并关闭；`SectionMap` 是唯一 holder 表，`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止；`activeCounts`/`activeByChunk` 为派生缓存。当前未发现 `DormantSectionHolder`/read-through 符号；最终独立审计为 PASS WITH RISKS，H3a/H3b view18 性能证据已补齐，P3/P4 仍未完成。
- 历史注记：`design.md` 4.3 后续已选定严格原版结构（方案 A），4.4 规定 D4 稀疏 source-row 结构；本条记录的是当时确认的严格原版方向。

### D2：客户端继续 air proxy（2026-11-02）

- 来源：用户接受。
- 内容：不要求客户端 section-absent 渲染；dormant section 在客户端用空 `LevelChunkSection` 占位，保留 Sodium/Iris 兼容路径。
- 偏离：`design.md` 第 12 节“客户端只处理收到的 section、不分配总高度数组”在 Sodium/Iris 兼容模式下不成立；该条现在由 `design.md` 9.1/9.2 区分，standalone 模式才要求稀疏渲染。
- 影响：客户端不实现 `ClientSectionCache`/垂直渲染窗口；`SectionClientHandler` 继续 dense 数组 + air proxy。

### D3：`getSections()` 固定 dense 占位，不整列物化（2026-11-02）

- 来源：用户明确要求“不保留任何能整列物化 section 的接口”。
- 内容：`getSections()` 返回原版世界范围的 dense 数组，长度 = `level.getSectionsCount()`；dormant 位置为空 `LevelChunkSection` 占位；不触发兼容模式、不从 SectionStore 物化整列。
- 历史注记：本条当时记录了对旧版 design 10.2 的覆盖；`9f27064` 已把 design 10.2 修正为 dense 占位语义，因此现在与设计一致。
- 影响：删除旧的整列物化接口；调用方需要 dormant 数据时使用 `getBlockState`/`getFluidState` read-through（过渡）或 SectionMap load-on-access（目标）。

### D4：Light 采用 column 天空光 + chunk-like block light（2026-11-02）

- 来源：用户确认。
- 内容：
  - 天空光按 column 处理：demo 默认露天；一个 section 的方块是否露天需要向上搜索；同 column 其他 section 没有阻挡时按 column 天空光处理，否则按被阻挡状态处理。
  - 环境/block light 参考原版 chunk 逻辑：卸载时移除/禁用光照数据，重新加载时恢复/重算。
  - column 中 active section 变化会导致该 column 所有 section 的光照更新。
- 当前状态：部分实现（捕获/恢复 + updateSectionStatus），column 天空光 dirty 模型未实现；目标模型已写入 `design.md` 7.1。
- 影响：需要 column dirty 队列 + section light 捕获/恢复；光照成本是 column 级，不是完全高度解耦。

### D5：当前里程碑不包含 P3 生成（2026-11-02）

- 来源：当前范围决定。
- 内容：当前只做服务端 section 生命周期/存储/加载/tick/light/实体/BE，不实现 P3 的 section 级 3D 生成。
- 偏离：`design.md` 1.3 决定 2 要求 demo 正式版包含完整 section 生成；当前里程碑不是完整 demo 验收。
- 历史注记：demo 目标仍是完整 section 生成；当前只是里程碑范围延后，不能把“当前不含 P3”写成设计目标。`design.md` 4.4 当前状态补充：P3 仍冻结，P1/P2 门禁通过前不开始。
- 影响：`SectionStatus` 在当前覆盖层只允许 EMPTY/FULL；中间生成阶段留到 P3；不得伪造生成阶段。

### D6：`dormant` 是派生术语，不是原版状态（2026-11-02）

- 来源：用户质询。
- 内容：原版没有 section 级 dormant；目标状态是“无 SectionHolder / INACCESSIBLE”，由 ticket/full status 派生；BitSet/read-through 只能作为临时缓存，不能作为语义状态。
- 影响：D4/R2 删除 `DormantSectionHolder`/BitSet/read-through；文档不得把 dormant 写成原版生命周期状态。D4 已实现，当前工作区未发现 `DormantSectionHolder`/read-through 符号；最终独立审计为 PASS WITH RISKS。

### D7：Iris/Sodium 兼容目标（2026-11-02）

- 来源：用户关注光影。
- 内容：目标栈 NeoForge 21.1.265 + Sodium 0.8.13 + Iris 1.8.14-beta.1；客户端保持 air proxy；不做自定义 section 渲染。
- 影响：不实现 section-absent 客户端渲染；该决定对应 `design.md` 9.1；如果未来要求 standalone 稀疏渲染，按 9.2 双模式处理。
- 当前状态（2026-11-08）：Sodium/Iris 已通过用户游戏内初步验收；这是兼容路径的运行时验证，不声称 P4 standalone section-absent 渲染完成。

## 2. 对派生文档的约束

- `handover.md` 只能写“当前状态”，不得写“设计已完成”；必须引用 design/readme 和测试证据。
- `p0-p2-completion-plan.md` 只能写任务/进度，不得把 P2 标成“缺：无”，除非有设计项和测试证据。
- `technical-report-*.md` 只能写问题/方案/风险，不得把临时兼容层写成最终架构。
- `acceptance-checklist.md` 必须注明验证的是“当前覆盖层 demo”还是 `design.md` 完整验收。
- `ensemble-test-plan.md` 必须与当前代码字段一致，不得引用已删除的旧整列兼容字段。
- 任何“已完成”声明必须能映射到具体设计项和测试证据；不再以单独 status 文档作为前提。
## P1/P2 Closure (2026-11-09)

P1/P2 gate is closed. Evidence: 111/111 unit tests; 74/74 GameTests; client autotest PASS_WITH_WARNINGS failures=0 verifyProblems=0; /maxy selftest 26 passed / 0 failed; persisttest setup -> restart -> check PASS; loadtest 500 PASS. Sodium/Iris compatibility is manual-only initial in-game acceptance and is not part of the automated gate; no P4/standalone claim. P3 is next; P4/P5 and H3 residuals remain. Historical sections above are retained.
