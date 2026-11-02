# MaxY 需求与决策日志

本文件只记录“用户确认的需求/范围变更/偏离”，不是设计目标本身。

## 0. 文档权威顺序

1. `docs/design.md`（初始提交 `b82f1e3` 的版本）与 `docs/readme.txt`：**唯一目标权威**。
2. 本文件：对设计目标的用户确认变更/偏离/范围决定。
3. `docs/status.md`（建议新增）：设计项 → 当前实现 → 测试证据 → 延后项的状态矩阵。
4. 其他文档（implementation-plan、p0-p2-completion-plan、handover、technical-report、acceptance-checklist、ensemble-test-plan、iris-sodium-compatibility 等）：派生的实施/状态/分析文档，**不是目标状态**，不得覆盖 design/readme 或本日志。

如果派生文档与 design/readme 冲突，以 design/readme 为准；如果本日志记录了明确偏离，以“design/readme + 本日志的偏离项”为准。

## 1. 决策记录

### D1：服务端 section 必须走 chunk 级生命周期（2026-11-02）

- 来源：用户明确要求。
- 内容：section 必须使用与 `ChunkMap`/`ChunkHolder`/`DistanceManager`/`ChunkLevel`/`FullChunkStatus` 对应的完整结构；`SectionMap`/`SectionHolder`/`SectionDistanceManager` 必须是生命周期权威。
- 禁止：把 `dormant` 做成 BitSet + read-through 的混合产物；把 `activeCounts`/`activeByChunk` 当实际状态；用伪 future/伪 `SectionStatus` 冒充生命周期。
- 目标状态：没有 `SectionHolder` = 未加载；需要访问时通过 `SectionMap.ensureSection(pos, FULL)` load-on-access；neighbor/shape update 复用原版 `NeighborUpdater`，不自造 pending 队列。
- 当前状态：未完成；当前 read-through/BitSet 是临时兼容层，必须由 R1/R2 删除。
- 影响：服务端生命周期 R1-R4 重构；设计 P1/P2 的 SectionMap/SectionHolder 目标仍有效。

### D2：客户端继续 air proxy（2026-11-02）

- 来源：用户接受。
- 内容：不要求客户端 section-absent 渲染；dormant section 在客户端用空 `LevelChunkSection` 占位，保留 Sodium/Iris 兼容路径。
- 偏离：`design.md` 第 12 节“客户端只处理收到的 section、不分配总高度数组”在 Iris/Sodium 兼容模式下不成立，标记为 P4 延后/兼容边界。
- 影响：客户端不实现 `ClientSectionCache`/垂直渲染窗口；`SectionClientHandler` 继续 dense 数组 + air proxy。

### D3：`getSections()` 固定 dense 占位，不整列物化（2026-11-02）

- 来源：用户明确要求“不保留任何能整列物化 section 的接口”。
- 内容：`getSections()` 返回原版世界范围的 dense 数组，长度 = `level.getSectionsCount()`；dormant 位置为空 `LevelChunkSection` 占位；不触发兼容模式、不从 SectionStore 物化整列。
- 偏离：`design.md` 10.2 原始“兼容模式按需物化整列”被本决定覆盖；设计文档保持原始目标，不在实施中改设计。
- 影响：删除 compat/整列物化接口；调用方需要 dormant 数据时使用 `getBlockState`/`getFluidState` read-through（过渡）或 SectionMap load-on-access（目标）。

### D4：Light 采用 column 天空光 + chunk-like block light（2026-11-02）

- 来源：用户确认。
- 内容：
  - 天空光按 column 处理：demo 默认露天；一个 section 的方块是否露天需要向上搜索；同 column 其他 section 没有阻挡时按 column 天空光处理，否则按被阻挡状态处理。
  - 环境/block light 参考原版 chunk 逻辑：卸载时移除/禁用光照数据，重新加载时恢复/重算。
  - column 中 active section 变化会导致该 column 所有 section 的光照更新。
- 影响：需要 column dirty 队列 + section light 捕获/恢复；光照成本是 column 级，不是完全高度解耦。
- 当前状态：部分实现（捕获/恢复 + updateSectionStatus），column 天空光 dirty 模型未实现。

### D5：当前里程碑不包含 P3 生成（2026-11-02）

- 来源：当前范围决定。
- 内容：当前只做服务端 section 生命周期/存储/加载/tick/light/实体/BE，不实现 P3 的 section 级 3D 生成。
- 偏离：`design.md` 1.3 决定 2 要求 demo 正式版包含完整 section 生成；当前里程碑不是完整 demo 验收。
- 影响：`SectionStatus` 在 P2 只允许 EMPTY/FULL；中间生成阶段留到 P3；不得伪造生成阶段。

### D6：`dormant` 是派生术语，不是原版状态（2026-11-02）

- 来源：用户质询。
- 内容：原版没有 section 级 dormant；目标状态是“无 SectionHolder / INACCESSIBLE”，由 ticket/full status 派生；BitSet/read-through 只能作为临时缓存，不能作为语义状态。
- 影响：R1/R2 删除 `DormantSectionHolder`/BitSet/read-through；文档不得把 dormant 写成原版生命周期状态。

### D7：Iris/Sodium 兼容目标（2026-11-02）

- 来源：用户关注光影。
- 内容：目标栈 NeoForge 21.1.265 + Sodium 0.8.13 + Iris 1.8.14-beta.1；客户端保持 air proxy；不做自定义 section 渲染。
- 影响：不实现 section-absent 客户端渲染；若未来要求，需双模式或 fork Sodium/Iris。

## 2. 对派生文档的约束

- `handover.md` 只能写“当前状态”，不得写“设计已完成”；必须引用本日志和 status。
- `p0-p2-completion-plan.md` 只能写任务/进度，不得把 P2 标成“缺：无”，除非 status 矩阵证明。
- `technical-report-*.md` 只能写问题/方案/风险，不得把临时兼容层写成最终架构。
- `acceptance-checklist.md` 必须注明验证的是“当前覆盖层/demo”还是“design.md 完整验收”。
- `ensemble-test-plan.md` 必须与当前代码字段一致，删除已删除的 compat 字段。
- 任何“已完成”声明必须能映射到 `docs/status.md` 的具体设计项和测试证据。
