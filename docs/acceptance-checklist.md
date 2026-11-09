# MaxY 玩家验收清单

> **非规范/派生状态，目标以 `docs/design.md` 与 `docs/readme.txt` 为准。** 本文验收的是**当前覆盖层 demo**，不是 `design.md` 的完整 section 生命周期验收。

## 最终状态（2026-11-08，取代下文旧 current-state 段落）

> 本节优先于下文 2026-11-07 及更早的“未提交 / D4 未完成 / 66 GameTest / Sodium-Iris 未验证 / H3 当前数据”表述；旧段落保留为历史。

- 架构：`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表，BFS 止于 `FULL_SECTION_LEVEL`，level 34..44 无 holder 行；source loss 执行 demote/dematerialize/recycle。view/entity/block simulation 分层为 `33/31/32`，simulation radius 与 view radius 取交集；ACCESS 是 100 tick bounded lease。
- D4/P1-P2：功能实现完成并获准纳入主线；最终独立审计为 **PASS WITH RISKS**，剩余风险不阻塞 D4 关闭。证据：115/115 单元测试、70/70 GameTest、客户端 autotest `PASS_WITH_WARNINGS` failures=0、`verifyProblems=0`、`restoreDrift=0`。
- 光照：网络队列 additive；sky-light-source drain/retry 与 packet gate 已落地；`ChunkHolderMixin` 将增量 light packet 发给所有 tracking 玩家。目标 `(54,-29,46)` 的 client/server sky 均为 `0`。
- Sodium/Iris：已通过用户游戏内初步验收；不声称 P4 standalone section-absent 渲染已完成。
- H3 最新：view18 static p50 9.320 / p95 15.567 / p99 21.590ms；horizontal p50 22.878 / p95 53.720 / p99 64.379ms；vertical p50 36.225 / p95 88.083 / p99 146.002ms。H3b vertical 尾延迟仍是已接受残余；P3/P4 仍冻结/延后。

适用版本：MaxY 0.1.0（NeoForge 21.1.265 / Minecraft 1.21.1 / Java 21）。
你只需要会进游戏、输入命令、走动和观察，不需要改配置文件，也不需要手动记坐标或输入 NBT。
**历史状态（2026-11-07，已被上方最终状态取代）sparse source-row addendum**：D4/P1-P2 使用稀疏 source-row holder。`SectionMap` 是唯一 holder 表；`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止；level 34..44 不创建 holder 行；source ticket 消失后 demote/dematerialize 并回收；存在真实玩家在线时 strict-view gate 生效，允许 vanilla forced chunk。Freecam 为纯客户端功能；严格 autotest 在偏移 -4/+4/+6/+8/+12 无服务端 holder/ticket/materialization，-3..+3 loaded/active。证据：115/115 单元测试、66/66 GameTest、客户端 autotest `PASS_WITH_WARNINGS` failures=0 warnings=1（既有 rendered-section 抖动警告）、`verifyProblems=0`；idle `viewDistance=3` 稳定后 p50 2.758ms / p95 4.102ms / p99 5.756ms，rested holders=343/storeSections=343；同场景 vanilla-like 对照 p50 5.4–7.3ms / p99 7.9–11.5ms。审计仍为 **PASS WITH RISKS**；D4/P1-P2 不是最终完成，剩余风险见下。
历史状态（2026-11-07，已被上方最终状态取代）：D4/P1-P2 稀疏 source-row 实现在 `d4-unified-holder` 工作区完成，实现记录见 `docs/d4-implementation-record.md`。最终独立审计 `docs/d4-audit-report.md` 为 **PASS WITH RISKS**：functional D4/P1-P2 sparse source-row contract 通过，独立证据为 115/115 单元测试、66/66 GameTest。历史证据：审计时 113/65（修复前）、D4 前 106/63。剩余风险包括 Sodium/Iris 运行时、P3/P4、view-movement/larger-distance/write-heavy 性能、block-entity/inventory persistence、same-tick chunk churn、`Can't keep up!` 警告、`computedPositions` 簿记、`docs/design.md` 13/14 过期（D4 范围外）、残留 `processUnloads` 重入、pinned-row 扫描成本和部分覆盖缺口。D4 **不是最终完成**：性能仅有 idle `viewDistance=3` 证据，Sodium/Iris 运行时、P3、P4 仍未完成；P3 仍冻结。真实客户端 `/maxy selftest` 最近记录仍是 `9f27064` 的 26 passed / 0 failed，D4 后未重跑。

## 1. 游戏内验收（必做）

### 1.1 自动化脚本（可选，推荐先跑）

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ensemble-test.ps1
```

报告在 `run/logs/ensemble-test-report.txt`。

- 脚本默认只跑构建、单测、GameTest 和服务端日志冒烟，**不会启动客户端，也不会自动按键、聚焦窗口或输入命令**。
- 客户端自测和重启持久化在报告里标记为 `MANUAL`，需要你按下面 1.2 / 1.3 自己完成。
- 如果 `run/eula.txt` 未接受，服务端冒烟会显示 `SKIP`，不影响游戏内验收。
- 加 `-RunClient` 只会启动客户端，命令仍由你自己输入；脚本不会替你执行 `/maxy selftest`。
- 自动化层出现 `FAIL` 时，把报告和同目录日志发给开发者。

### 1.2 客户端自测 `/maxy selftest`

进入任意已加载的世界，输入：

```
/maxy selftest
```

该命令需要 2 级权限；单人世界开启作弊即可，服务器请让管理员给你权限。
section 加载范围直接跟随游戏设置中的 chunk 加载范围（服务端 view distance / 玩家视距），MaxY 没有自定义激活半径，也不需要为范围改任何配置。
然后看聊天栏，等待约 10-15 秒（自测按服务器 tick 推进，约 200 游戏刻）。测试期间人物会被固定在测试区，**请不要移动、跳跃或传送**。

- 自测会在 `maxy:maxy_tall` 的一个远处测试区临时放置石头、箱子、熔炉、火把和一只僵尸，结束后自动清理。
- 测试区在远处，正常不会碰到你的建筑；测试结束无论成功失败都会把你传送回原位。
- 聊天栏会逐条显示 `[MaxY selftest] PASS ...` 或 `FAIL ...`。
- 最后一行应为：

```
MaxY selftest: X passed, 0 failed
```

- 看到 `0 failed` 即表示这一项在当前覆盖层 demo 中通过；最近一次记录是 26 passed / 0 failed（`9f27064`），D3/D4 后未重跑。
- 自测会输出一条 `BENCHMARK ... maxPerColumn=X/Y ...`：`X` 是单个 column 同时激活的最大 section 数，`Y` 是该维度的 section 总数；`X < Y` 证明当前激活范围任何情况下都不会完整加载整个 column，但它验证的是 `SectionRuntime.activeCounts` 派生缓存，不是直接以 `SectionMap` holder/level 作状态断言。同一行还会显示 `active`、`lastTickNanos`/`lastTickMs`、`randomTickCalls`/`randomTickSections`、`holders`、`visible`、`storeSections` 和 `guardHits`。多视图或强制加载触发上限时 `guardHits` 会增加，这是保护行为，不是失败。
- 如果有 `FAIL`，把聊天栏最后几行截图发给开发者即可。
- 测试中如看到 `SKIP`，表示对应开关关闭，不是失败。

### 1.3 重启持久化 `/maxy persisttest`

不需要 `/save-all`。按下面三步操作：

1. 在任意已加载世界输入：

   ```
   /maxy persisttest setup
   ```

   等待聊天栏出现：

   ```
   MaxY persisttest: setup complete, restart world then run /maxy persisttest check
   ```

2. 退出世界并重新进入，或者完全重启客户端，再进入同一个世界。

3. 输入：

   ```
   /maxy persisttest check
   ```

   看到下面这一行即通过：

   ```
   MaxY persisttest: PASS
   ```

   如果看到 `MaxY persisttest: FAIL missing: ...`，把该行截图发给开发者。

4. 检查完成后输入 `/maxy persisttest clear` 清理测试区。

说明：

- 测试区在 `maxy:maxy_tall` 的远处（12008, 500, 12008），包含一个石头方块、一个装有 3 颗钻石的箱子和一只名为 `maxy-persist-zombie` 的持久化僵尸。
- `setup` 成功后不会自动 check；必须重启世界后再执行 check，否则会提示“未重启”失败，避免把内存中的场景误报为持久化成功。
- `check` 只验证一次，不会循环重试。
- 如果维度未加载或保存失败，命令会立即输出 `FAIL`。

### 1.4 手动保存

- 不要使用 `/save-all`：它是原版命令，要求权限等级 4，测试玩家通常只有 `/maxy` 的等级 2，客户端会显示未知命令。
- 如果需要手动保存，使用 `/maxy save`（权限 2）。它内部调用 `saveEverything(true, true, true)`，成功或失败都会在聊天栏提示。

## 2. 1024 高度维度（必做）

输入：

```
/maxy dim
```

确认：

- 你被传送到 `maxy:maxy_tall` 维度。
- 按 F3，Y 坐标是 128，向上飞/搭方块可以一直到达接近 1024 的高度。
- 在维度里正常走动、放置方块、挖掉方块，游戏不崩、不卡死。

## 3. 自由相机 F6（必做）

按 `F6` 开启自由相机：

- 玩家身体冻结，不再跟着视角移动。
- 鼠标可以独立转动相机。
- WASD（以及空格/Shift）只移动相机，不移动玩家。
- 再按 `F6` 关闭，视角回到玩家。

如果以上都符合，自由相机通过。

## 4. 常规游戏内视觉复核（可选，但建议做一次）

详细检查已经由第 1 节的游戏内自测自动完成。这里只做一次最简单的肉眼确认，不需要搭大型装置：

1. 在 `maxy:maxy_tall` 的高处放一个箱子，里面放 3 个钻石；旁边放一个石头方块。
2. 走远或向下移动，直到它们从视野中消失，再走回来。

确认：

- 走远后，箱子和石头从视野中消失（section 已休眠）。
- 返回后，它们重新出现。
- 箱子里仍然是 3 个钻石。
- 没有出现重复的箱子或方块。

如果这一步正常，视觉复核通过。僵尸、熔炉、火把、强制加载等细节以第 1 节自测结果为准。

## 5. 可选检查

- `/maxy benchmark`：输出当前维度的 1024 基线摘要，包括 `sectionsCount`、`active`、`maxPerColumn=X/Y`、`columnsAtCapacity`、`lastTickNanos`/`lastTickMs`、`randomTickCalls`/`randomTickSections`、`holders`、`visible`、`storeSections`、`guardHits`、`maxVerticalRadius` 和 `baseline1024=yes/no`。它不修改世界，也不证明设计级生命周期完成。
- `/maxy save`：权限 2，保存全部区块并给出成功/失败反馈；不需要 `/save-all`。
- `/maxy sections verify`：输出 `MaxY: OK, no section lifecycle issues found.` 即通过。它不是必做项。
- `/maxy sections status`：会显示 `maxPerColumn=X/Y`、`columnsAtCapacity=N`、`guardHits=N`。`maxPerColumn` 的分子必须始终小于分母；`guardHits` 大于 0 表示多视图/强制加载触发了 column 上限保护。
- `/maxy loadtest [count]`：可选直观负载对比。权限 2，默认召唤 500 只僵尸（范围 1..2000），在 `maxy:maxy_tall` 远处测试区依次显示 `active`、`moved-out`、`restored` 三组 `entities=... sectionActive=... avgTickMs=...`，最后输出 `MaxY loadtest: PASS`。`avgTickMs` 只用于对比当前机器上的 tick 耗时，不参与 PASS；测试结束会清理实体并把你送回原位。预期能看到实体数从 `count` 变为 0（移出 section）再恢复为 `count`。

## 6. 验收结论

### 6.1 当前覆盖层 demo 验收

- **游戏内一键自测 `0 failed` + 持久化 check `PASS` + 第 2/3 节检查通过 = 当前覆盖层 demo 验收通过。**
- 如果先跑了 ensemble 脚本，自动化层应全部 `PASS` 或 `SKIP`（EULA 未接受时服务端冒烟为 `SKIP`）；客户端和重启步骤仍以聊天栏结果为准。
- 第 4 节视觉复核可选；第 5 节可选，不影响覆盖层 demo 结论。
- 自测、持久化或视觉检查失败时，把报告或聊天栏输出截图发给开发者，不要继续做后面的边界测试。

### 6.2 design 完整验收（未通过）

- `selftest 0 failed`、GameTest 70/70、单元测试 115 个都**不等于** `design.md` 12 或 P4 完成。最终独立审计为 **PASS WITH RISKS**；D4/P1-P2 sparse source-row 合同通过并已关闭，但 design 12 的完整生命周期和 P4 仍未完成。
- design 级验收至少还需要：tick/entity/BE/light 由 full status 驱动的完整证据、design 7.1 光照模型、design 9 两种客户端模式、P3 section 级 3D 生成、P4，以及 design 12 逐条证据。H3a/H3b view18 性能证据已补充；H3b vertical 尾延迟仍为已接受残余；Sodium/Iris 已通过游戏内初步验收。
- 详见 `docs/d4-implementation-record.md`、`docs/d4-audit-report.md`、`docs/d4-section-holder-table.md`、`docs/design.md` 4.3/4.4/7.1/9/10.2 和 `docs/p0-p2-completion-plan.md`。

## 7. P3/P4 与设计边界说明

以下不属于本次玩家覆盖层验收范围：

- 地形生成仍由原版区块生成器完成，还没有 section 级独立生成（P3）。P3 仍冻结，P1/P2 门禁通过前不开始。
- 已实现最小的 section 方块/方块实体更新包，但还没有 `ClientSectionCache`、垂直渲染窗口、实体 section 同步和光照 section 同步；初始区块包仍是整列结构。当前客户端是 design 9.1 的 air proxy，standalone sparse 模式（9.2）未实现。
- 休眠数据走独立 section 存档；保存/卸载路径只处理该 chunk 的 store 条目，不整列恢复。`getSections()` 按 design 10.2 固定返回原版 dense 数组，dormant 位置用空 `LevelChunkSection` 占位，不物化，也不计入 active section 范围；active 数仍受 `< sectionsCount` 硬上限保护。
- 当前 D4/P1-P2 使用稀疏 source-row holder：`SectionMap` 是唯一 holder 表，`SectionDistanceManager` 保留紧凑 `levels` 表保存传播 level，BFS 在 `FULL_SECTION_LEVEL` 停止；level 34..44 不创建 holder 行；source ticket 消失后 demote/dematerialize 并回收。`SectionRuntime.activeCounts`/`activeByChunk` 是增量派生缓存。访问未物化 section 走 `SectionMap.ensureSection`/load-on-access。最终独立审计为 PASS WITH RISKS；D4 已关闭，P3/P4 仍未完成。
- 计划刻、流体刻、光照仍主要依赖区块级容器/管理器，只按 section 做入口门控；design 7.1 的 column 天空光 + chunk-like block light 未完整实现。
- 直接读取 `getSections()` 数组的调用方会在 dormant 位置看到空占位；需要已保存数据时走 `SectionMap` load-on-access，不保留 read-through 语义。
- 强制加载区块只按该列地表附近的垂直窗口激活 section，不再覆盖整列；单列 active 数仍受 `< sectionsCount` 硬上限保护；存在真实玩家在线时 strict-view gate 生效，允许 vanilla forced chunk。
- 自由相机是纯客户端功能，只移动相机，不创建服务端 holder/ticket/materialization，也不改变服务端加载范围；要看区块装卸请移动玩家。
- `/save-all` 是原版权限等级 4 命令，验收流程不使用；持久化和手动保存分别使用 `/maxy persisttest` 与 `/maxy save`（权限 2）。

以上边界即使出现现象，也不影响当前覆盖层 demo 验收；design 12 完整验收仍需后续 lifecycle 工作、P3/P4 和逐条映射。H3 性能与 Sodium/Iris 初步验收证据已补齐，但 H3b vertical 尾延迟仍作为残余跟踪。
## P1/P2 Closure (2026-11-09)

P1/P2 gate is closed. Evidence: 111/111 unit tests; 74/74 GameTests; client autotest PASS_WITH_WARNINGS failures=0 verifyProblems=0; /maxy selftest 26 passed / 0 failed; persisttest setup -> restart -> check PASS; loadtest 500 PASS. Sodium/Iris compatibility is manual-only initial in-game acceptance and is not part of the automated gate; no P4/standalone claim. P3 is next; P4/P5 and H3 residuals remain. Historical sections above are retained.
