# MaxY 文档一致性审计

> **非规范/一次性记录，目标以 `docs/design.md` 与 `docs/readme.txt` 为准。** 本文是针对旧 HEAD 的审计快照，不是当前状态或目标；其中的过期提交号、旧字段和“已完成”引用仅作历史证据。

**最终状态（2026-11-08，取代下文所有旧 current-state 表述）**：D4/P1-P2 功能实现完成并获准纳入主线，最终独立审计维持 **PASS WITH RISKS**，剩余风险不阻塞 D4 关闭。当前架构：`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表，BFS 止于 `FULL_SECTION_LEVEL`，level 34..44 无 holder 行；source loss demote/dematerialize/recycle；view/entity/block simulation 为 `33/31/32`，simulation radius 与 view radius 取交集；ACCESS 为 100 tick bounded lease。证据：115/115 单元测试、70/70 GameTest、客户端 autotest `PASS_WITH_WARNINGS` failures=0、`verifyProblems=0`、`restoreDrift=0`；`ChunkHolderMixin` 发送增量 light packet 给所有 tracking 玩家，目标 `(54,-29,46)` client/server sky 均为 `0`。Sodium/Iris 已通过用户游戏内初步验收，不声称 P4 standalone 已完成。H3 最新：view18 static p50 9.320 / p95 15.567 / p99 21.590ms；horizontal p50 22.878 / p95 53.720 / p99 64.379ms；vertical p50 36.225 / p95 88.083 / p99 146.002ms；H3b vertical 尾延迟为已接受残余，P3/P4 仍冻结/延后。下文 2026-11-02 至 2026-11-07 的审计段落均为历史。

日期：2026-11-02  
审计范围：`docs/design.md`、`docs/readme.txt`、`docs/implementation-plan.md`、`docs/p0-p2-completion-plan.md`、`docs/handover.md`、`docs/technical-report-section-unload.md`、`docs/acceptance-checklist.md`、`docs/ensemble-test-plan.md`、`docs/section-storage-format.md`、`docs/iris-sodium-compatibility.md`，以及当前代码/提交。

当前注记（HEAD `9f27064`）：`design.md` 已由 PM 修订（4.3 生命周期模型、7.1 light、9 客户端两模式、10.2 `getSections()` dense 占位、12/13/14）；handover、p0-p2 plan、technical report、acceptance、ensemble、storage、iris 文档已按派生状态更新。本文第 2-4 节引用的 `9b1a942`/`355564f`、“未提交”、“P2 收尾完成”、旧 compat 字段等均为**审计时历史**，不代表当前 HEAD。

**后续状态（2026-11-06，历史注记）**：D3 已归档于 `1aea640`；失败的 D4 holder-ring 候选已独立归档于 `ac3ed20`（分支 `archive/d4-failed-candidate`）。当前分支 `d4-unified-holder` 从 `1aea640` 开始；D4 设计见 `docs/design.md` 4.3/4.4 和 `docs/d4-section-holder-table.md`。该日记录的是 D4 实现前状态，测试计数 106 个单元测试、63 个 GameTest（2026-11-04 日志 63/63）为**历史计数**。本文第 2-4 节中“4.3 模型未决定/待对比”、旧测试计数（77/40）和 R1-R4 表述均为 `9f27064` 时点的历史。

**后续状态（2026-11-07，最终 re-audit 后）**：D4/P1-P2 已收敛为稀疏 source-row 实现（`d4-unified-holder` 工作区，未提交），实现记录见 `docs/d4-implementation-record.md`。最终独立审计 `docs/d4-audit-report.md` 为 **PASS WITH RISKS**：functional D4/P1-P2 sparse source-row contract 通过，独立证据 115/115 单元测试、66/66 GameTest。历史证据：审计时 113/65（修复前）、D4 前 106/63。剩余风险包括性能仅测 idle `viewDistance=3`（view-movement/larger-distance/write-heavy 未测）、`Can't keep up!` 警告、`computedPositions` 簿记、`docs/design.md` 13/14 过期（D4 范围外）、残留 `processUnloads` 重入、pinned-row 扫描成本和部分覆盖缺口。D4 不是最终完成：Sodium/Iris 运行时、P3、P4 仍未完成；P3 仍冻结。

**2026-11-07 sparse source-row addendum（取代上条及本文件旧 unified/full-ring 描述）**：`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止；level 34..44 不创建 holder 行；source ticket 消失后 demote/dematerialize 并回收；存在真实玩家在线时 strict-view gate 生效，允许 vanilla forced chunk。Freecam 为纯客户端功能；严格 autotest 在偏移 -4/+4/+6/+8/+12 无服务端 holder/ticket/materialization，-3..+3 loaded/active。证据：115/115 单元测试、66/66 GameTest、客户端 autotest `PASS_WITH_WARNINGS` failures=0 warnings=1（既有 rendered-section 抖动警告）、`verifyProblems=0`；idle `viewDistance=3` 稳定后 p50 2.758ms / p95 4.102ms / p99 5.756ms，rested holders=343/storeSections=343；同场景 vanilla-like 对照 p50 5.4–7.3ms / p99 7.9–11.5ms。审计仍为 PASS WITH RISKS；剩余风险：Sodium/Iris 运行时、P3/P4、view-movement/larger-distance/write-heavy 性能、block-entity/inventory persistence、same-tick chunk churn、`/maxy selftest` D4 后未重跑。本文第 5 节及其他“统一 holder 表/独立 levels 表已移除”式历史描述均按旧 D4 候选理解，已被本注记取代。

## 0. 结论

当前文档体系存在结构性问题：

1. **没有区分“设计目标 / 当前实现 / 验收结果 / 延后项”**。`design.md` 是目标架构，但 `handover.md`、`p0-p2-completion-plan.md`、`acceptance-checklist.md` 把部分目标写成了已完成，导致项目状态被高估。
2. **没有需求决策日志**。客户端 air proxy、`getSections()` 不整列物化、服务端必须 chunk-like、light 采用 column 模型等新决定没有统一记录，设计文档被零散修改，其他文档不同步。
3. **没有单一状态矩阵**。设计验收项、代码实现、GameTest/客户端测试、延后项没有一一对应；selftest/GameTest 数量被当作“设计验收通过”的证据，但测试只覆盖覆盖层路径。
4. **文档更新由多个子线程分时完成，存在大量过期提交号、过期文件名、过期字段名和互相矛盾的状态描述。**

## 1. 文档权威顺序（历史建议，status 文档一项未采纳）

当时建议固定为：

1. `docs/design.md`：目标架构和设计约束（不是当前状态）。
2. `docs/requirements-log.md`（建议新增）：按日期记录用户决定/范围变更。
3. `docs/status.md`（建议新增）：设计项 → 当前实现 → 测试证据 → 延后项的状态矩阵。
4. `docs/handover.md`：当前里程碑摘要，只引用 status，不重复断言。
5. `docs/technical-report-*.md`：问题/方案/风险，不承载“已完成”状态。
6. `docs/acceptance-checklist.md` / `docs/ensemble-test-plan.md`：当前可执行的验收，必须注明验证的是“覆盖层/demo”还是“设计完整生命周期”。

## 2. 关键不一致（历史审计发现，引用旧 HEAD/旧字段，不代表当前状态）

### 2.1 `handover.md` 过度声明且过期

- 第 4 行：当前提交写 `9b1a942`，并称 `getSections` 清理“未提交”；实际 HEAD 已是 `8582097`，清理已提交。
- 第 9 行标题“已完成并通过验收”，第 16-18 行把 P2 方块/方块实体/实体/tick/light 和独立存档写成完成；审计时服务端仍是 `activeCounts` + BitSet/read-through 覆盖层，`SectionMap` 不是权威，不能算 P0-P2 完整验收。
- 第 36 行把 `dormant` 描述成由 `FullSectionStatus`/ticket 派生；实际代码仍由 `DormantSectionHolder` BitSet + read-through 表达，和这句话不一致。
- 第 59 行仍把 `DormantSectionHolder` 列为主架构组件；该接口正是当前要求要删除的混合产物。
- 第 165 行写 GameTest 40/40，但没有说明这些测试验证的是覆盖层，不是设计完整 section 生命周期。
- 第 197 行仍写“S6/S7 变更未提交，当前 HEAD 355564f”，与第 4 行和实际 HEAD 三重矛盾。

### 2.2 `p0-p2-completion-plan.md` 把 P2 写成完成

- 第 30 行：“缺：无（P2 收尾完成）”。审计时 `SectionMap`/`SectionHolder`/`SectionDistanceManager` 不是权威，`dormant` 仍是混合产物，服务端完整生命周期未完成。
- 第 14-16 行把 `SectionMap` 等写成已完成；审计时实际是骨架，`SectionRuntime.activeCounts` 才是实际状态。
- 第 20-29 行把 S3/S4 的 tick/light/entity 写成完成；实际 tick/light/entity 仍主要依赖 column 容器/管理器，SectionHolder full status 没有驱动。
- 基线 `d9dafb0` 已过期，后续提交和需求变化没有反映。

### 2.3 `technical-report-section-unload.md` 把临时兼容层当成结论

- 第 5 行结论先说 block/BE read-through、写入激活、负缓存“已完成”，但没有明确“SectionMap 权威化未完成、当前不是 chunk-like 生命周期”。
- 第 11-12 行把 `DormantSectionHolder`/BitSet 描述成派生缓存；当前要求是删除这个混合产物，报告没有把它标为“临时/待删除”。
- 第 18-22 行描述 materialize/dematerialize 和 read-through 是当前实现，但没有说明它违反“dormant 不能作为混合产物”的新要求。
- 报告中的“服务端收尾”容易被读成“服务端完整生命周期完成”，与当前代码和用户要求不符。

### 2.4 `acceptance-checklist.md` 把覆盖层验收当成设计验收

- 第 43-44 行：`selftest 0 failed` 和 `maxPerColumn < sectionsCount` 被当成 P0-P2 验收依据；这些指标验证的是当前覆盖层/active 集合，不是 `design.md` 第 12 节的完整 section 生命周期。
- 第 156-158 行说明 dormant/read-through/getSections dense，但没有说明服务端 `SectionMap` 权威化、实体/BE/tick/light full status 仍未完成。
- 没有区分“当前 demo 可玩”与“设计验收通过”。

### 2.5 `ensemble-test-plan.md` 有过期字段和覆盖缺口

- L1 表格（第 39 行）仍把 `compat` 列为覆盖项；`compat` 已删除。
- L3（第 41 行）仍要求 `compatColumns=0`；该字段已删除。
- L5（第 124、133 行）仍输出 `compatColumns`；应删除。
- L1 当时说当前 `N >= 22`；审计时 GameTest 已到 40，脚本已动态统计，文档当时过期（当前以源码/报告为准）。
- 没有 R1-R4 重构阶段的测试层：SectionMap authority、holder full status、load-on-access、entity/BE/tick/light full status 驱动、no-read-through/no-BitSet 门禁。

### 2.6 `implementation-plan.md` 与设计阶段/当前需求脱节

- 第 94 行仍写“客户端只处理收到的 section，不分配总高度数组”；当前用户已接受客户端 air proxy，这是 P4 延后项，不是当前验收项。
- M4/M5/M6/M7 与 `design.md` 的 P2/P3/P4/P5 编号不一致；没有 R1-R4 服务端权威化拆分。
- 第 111 行虽改成 `getSections()` dense，但没有说明“不保留整列物化接口”的新决定和 read-through 临时性。
- 没有记录客户端 air proxy / Sodium-Iris 兼容决定。

### 2.7 `section-storage-format.md` 容易让人误以为 P2 完整

- 文档准确描述了 per-section 存储格式，但“运行时接入（S2）”只说明保存/加载接线，没有说明审计时服务端生命周期仍是 column 覆盖层、`SectionMap` 未权威化、read-through/BitSet 待删除。
- 需要增加“存储层完成 ≠ section 生命周期完成”的状态说明。

### 2.8 `iris-sodium-compatibility.md` 把目标方案写成当前方案

- 方案 A 写“服务端 section-first + 客户端 column facade”作为推荐；当前服务端还没有 section-first 权威结构，只是 read-through 覆盖层。
- 需要标注“这是目标兼容路径，不是当前实现状态”；否则读者会误以为已经实现。

### 2.9 `design.md` 与当前要求的脱节

`design.md` 总体仍是正确目标，但有 4 个需要显式决策记录/修订的点：

1. **第 25 行**：demo 正式版包含完整 section 生成；当前范围明确把 P3 生成延后。这是范围变更，设计文档没有记录“当前里程碑不包含 P3”。
2. **第 361 行**：客户端只处理收到的 section、不分配总高度数组；当前用户已接受客户端 air proxy，这是与设计验收的显式偏离，必须记录为 P4 延后/兼容边界。
3. **第 10.2 节 `getSections()`**：已改成 dense 占位、不整列物化；但设计其他部分/旧文档仍可能引用“兼容模式/物化”，需要全仓同步。
4. **“休眠 section”术语**：设计把“休眠 section”当成接近原版未加载 chunk 的派生状态；当前实现是 BitSet/read-through 混合，且用户要求 section 必须走 chunk 逻辑。设计需要明确：
   - dormant 不是原版状态；
   - 目标状态是“无 SectionHolder / INACCESSIBLE”；
   - 不允许 BitSet/read-through 作为语义状态。
5. **Light 模型**：用户已确定 column 级天空光 + chunk-like block light + active 集合变化触发整列光照更新；`design.md` 仍只写“Heightmap/light 随 section 生命周期”，没有记录这个具体模型。

### 2.10 `readme.txt` 与当前范围

- `docs/readme.txt` 的 demo 目标包含“区块创建以 section 为单位、方块放置裁切到 section 加载”，当前 P3 延后，尚未实现；文档没有状态说明，容易被误读为已满足。

## 3. 代码与文档的直接冲突

| 文档说法 | 当前代码事实 |
|---|---|
| `handover`/`p0-p2`：P2 完成、SectionMap 权威 | 审计时 `SectionRuntime.activeCounts`/`activeByChunk` 是实际状态；`SectionMap` 只是镜像 |
| `dormant` 由 FullSectionStatus/ticket 派生 | `DormantSectionHolder` BitSet + read-through 实际决定方块访问 |
| section 级 tick/light/entity 完成 | `SectionTicks`/`SectionEntityBridge`/`ServerLevelMixin` 仍依赖 column 容器/管理器 |
| `getSections` dense、不物化 | 已实现，但文档中仍有旧“compat/物化”字段和描述 |
| 客户端 air proxy | 已实现，但 `implementation-plan`/`design` 仍写“客户端只处理 section/不分配总高度” |
| GameTest 40/40 代表验收 | 测试覆盖覆盖层路径，未覆盖 SectionMap authority/load-on-access/full status 驱动 |

## 4. 建议的修复顺序

1. 新增 `docs/requirements-log.md`，记录：
   - 客户端 air proxy 决定；
   - `getSections()` dense 占位、不整列物化决定；
   - 服务端必须 chunk-like、删除 dormant BitSet/read-through 决定；
   - light column 模型决定；
   - P3/P4 延后范围。
2. 新增 `docs/status.md`，逐条映射 `design.md` 第 12 节验收项到：目标/当前实现/测试证据/延后项。（历史建议，未采纳；当前以测试报告和代码为准。）
3. 重写 `handover.md`：更新 HEAD、删除过期提交/文件名、把 P0-P2 状态改为“覆盖层可用，设计完整生命周期未完成”，并引用 R1-R4。
4. 修正 `p0-p2-completion-plan.md`：把 P2 “缺：无”改为“服务端 SectionMap 权威化/R1-R4 未完成”。
5. 修正 `technical-report-section-unload.md`：明确 read-through/BitSet 是临时兼容层，当前不是 chunk-like 生命周期；把 SectionMap authority 列为待完成。
6. 修正 `acceptance-checklist.md`：区分“当前覆盖层 demo 验收”和“design.md 完整生命周期验收”；删除把 selftest 0 failed 直接等同于 P0-P2 设计验收的表述。
7. 修正 `ensemble-test-plan.md`：删除 compat 字段，更新 N；增加 R1-R4 测试层和静态门禁（禁止 `DormantSectionHolder`/read-through/activeCounts 等旧结构）。
8. 修正 `design.md`：增加上述 5 个决策注记；保留目标架构，但明确“当前里程碑范围”。
9. 修正 `iris-sodium-compatibility.md`/`section-storage-format.md`/`readme.txt`：标注“目标/当前/延后”，避免把方案当成状态。

## 5. 权威文档修正（历史记录，已被 `9f27064` 更新）

当前唯一目标权威是 **`docs/design.md`（现已含 2026-11-06 的 4.3/4.4 修订）和 `docs/readme.txt`**；其余文档是实施/状态/分析文档，不是目标状态。

因此：

- `9f27064` 已由 PM 直接修订 `docs/design.md`：4.3 section 生命周期模型（严格原版 vs 轻量覆写，待对比；后续 4.3 已选定方案 A，4.4 规定 D4 统一 holder 表）、7.1 light 模型、9 客户端 Sodium/Iris 两模式、10.2 `getSections()` dense 占位、12/13/14 修正。派生文档不再要求“恢复 b82f1e3 原始 design”。
- `docs/requirements-log.md` 是历史一次性记录（D1-D7），其中与当前 design 冲突处已标注历史；不再新增 `docs/status.md` 一类状态文档。
- 本审计中列出的 handover/plan/acceptance/ensemble 的“完成”声明，仍应视为派生文档状态，不得覆盖 design/readme。
- 所有“已完成”必须能映射到设计项和测试证据；测试状态以 `run/logs/ensemble-test-report.txt` 为准。

## 6. 结论

当前不是“文档写错了一两处”，而是缺少**需求决策日志 + 状态矩阵 + 目标/实现/验收分层**。这导致：

- 子线程按不同文档理解目标，产出互相矛盾的“完成”声明；
- 测试通过被误当成设计验收；
- 用户看到 handover/plan 的“完成”与实际代码行为不一致。

在继续 R1/R2 重构前，应先修复文档权威结构和上述状态声明；否则后续子线程仍会围绕错误状态工作。
## P1/P2 Closure (2026-11-09)

P1/P2 gate is closed. Evidence: 111/111 unit tests; 74/74 GameTests; client autotest PASS_WITH_WARNINGS failures=0 verifyProblems=0; /maxy selftest 26 passed / 0 failed; persisttest setup -> restart -> check PASS; loadtest 500 PASS. Sodium/Iris compatibility is manual-only initial in-game acceptance and is not part of the automated gate; no P4/standalone claim. P3 is next; P4/P5 and H3 residuals remain. Historical sections above are retained.
