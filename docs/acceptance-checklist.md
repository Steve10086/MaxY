# MaxY 玩家验收清单

> **非规范/派生状态，目标以 `docs/design.md` 与 `docs/readme.txt` 为准。** 本文验收的是**当前覆盖层 demo**，不是 `design.md` 的完整 section 生命周期验收。

适用版本：MaxY 0.1.0（NeoForge 21.1.265 / Minecraft 1.21.1 / Java 21）。
你只需要会进游戏、输入命令、走动和观察，不需要改配置文件，也不需要手动记坐标或输入 NBT。
当前测试基线（HEAD `9f27064`）：77 个单元测试、40 个 GameTest、真实客户端 `/maxy selftest` 26 passed / 0 failed。这些结果只证明覆盖层 demo 可运行，不等同于 design 12 设计验收。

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

- 看到 `0 failed` 即表示这一项在当前覆盖层 demo 中通过；当前基线是 26 passed / 0 failed。
- 自测会输出一条 `BENCHMARK ... maxPerColumn=X/Y ...`：`X` 是单个 column 同时激活的最大 section 数，`Y` 是该维度的 section 总数；`X < Y` 证明当前激活范围任何情况下都不会完整加载整个 column，但它验证的是 `SectionRuntime.activeCounts` 覆盖层，不是 `SectionMap` 权威生命周期。同一行还会显示 `active`、`lastTickNanos`/`lastTickMs`、`randomTickCalls`/`randomTickSections`、`holders`、`visible`、`storeSections` 和 `guardHits`。多视图或强制加载触发上限时 `guardHits` 会增加，这是保护行为，不是失败。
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

- `selftest 0 failed`、GameTest 40/40、单元测试 77 个都**不等于** `design.md` 12 的完整验收。
- design 级验收至少还需要：`SectionMap`/`SectionHolder`/`SectionDistanceManager` 权威化（design 4.3）、删除 `DormantSectionHolder`/read-through 临时层、tick/entity/BE/light 由 full status 驱动、design 7.1 光照模型、design 9 两种客户端模式、P3 section 级 3D 生成，以及 design 12 逐条证据。
- 详见 `docs/p0-p2-completion-plan.md` 的 R1-R4 和 `docs/design.md` 4.3/7.1/9/10.2。

## 7. P3/P4 与设计边界说明

以下不属于本次玩家覆盖层验收范围：

- 地形生成仍由原版区块生成器完成，还没有 section 级独立生成（P3）。
- 已实现最小的 section 方块/方块实体更新包，但还没有 `ClientSectionCache`、垂直渲染窗口、实体 section 同步和光照 section 同步；初始区块包仍是整列结构。当前客户端是 design 9.1 的 air proxy，standalone sparse 模式（9.2）未实现。
- 休眠数据走独立 section 存档；保存/卸载路径只处理该 chunk 的 store 条目，不整列恢复。`getSections()` 按 design 10.2 固定返回原版 dense 数组，dormant 位置用空 `LevelChunkSection` 占位，不物化，也不计入 active section 范围；active 数仍受 `< sectionsCount` 硬上限保护。
- 服务端实际激活状态仍是 `SectionRuntime.activeCounts`/`activeByChunk`；`SectionMap` 不是权威，`DormantSectionHolder` BitSet + read-through 是临时兼容层。
- 计划刻、流体刻、光照仍主要依赖区块级容器/管理器，只按 section 做入口门控；design 7.1 的 column 天空光 + chunk-like block light 未完整实现。
- 直接读取 `getSections()` 数组的调用方会在 dormant 位置看到空占位；过渡期需要已保存数据时可使用 `getBlockState`/`getFluidState` read-through，目标路径是 `SectionMap` load-on-access。
- 强制加载区块只按该列地表附近的垂直窗口激活 section，不再覆盖整列；单列 active 数仍受 `< sectionsCount` 硬上限保护。
- 自由相机只移动相机，不改变服务端加载范围；要看区块装卸请移动玩家。
- `/save-all` 是原版权限等级 4 命令，验收流程不使用；持久化和手动保存分别使用 `/maxy persisttest` 与 `/maxy save`（权限 2）。

以上边界即使出现现象，也不影响当前覆盖层 demo 验收；design 12 完整验收仍需 R1-R4、P3/P4 和逐条映射。
