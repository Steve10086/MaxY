# MaxY Ensemble 测试计划（P0-P2 收尾，S5 修正版）

适用基线：NeoForge 21.1.265 / Minecraft 1.21.1 / Java 21，HEAD `d9dafb0` + S5 修正。
目标：把 P0-P2 的验收固定为可重复的 L0-L5 矩阵；自动化脚本只负责构建、单测、GameTest 和服务端日志冒烟，客户端与重启持久化由用户按提示手动执行。

## 1. 重要权限说明：不要使用 `/save-all`

- 原版 `/save-all` 命令存在，但 `SaveAllCommand` 要求权限等级 **4**。
- 测试玩家在单人作弊世界通常只有 `/maxy` 需要的权限等级 **2**，因此客户端会显示“未知命令”或拒绝执行。
- 本计划的所有保存动作都不依赖 `/save-all`，改用：
  - `/maxy save`：权限 2，内部调用 `source.getServer().saveEverything(true, true, true)`，成功/失败都有聊天反馈，返回 1/0。
  - `/maxy persisttest setup` / `clear`：权限 2，内部同样调用 `saveEverything(true, true, true)`。
- 不要再把 `/save-all` 写进验收步骤，也不要在脚本里发送 `/save-all`。

## 2. 运行入口

默认（构建、单测、GameTest、构建产物、服务端日志冒烟，**不启动客户端、不发送任何按键**）：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ensemble-test.ps1
```

只跑构建、单测和 GameTest：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ensemble-test.ps1 -SkipServer
```

可选参数：

- `-SkipBuild`：跳过 `compileJava` 和 `build`。
- `-SkipUnitTests`：跳过 `test`。
- `-SkipGameTests`：跳过 `runGameTestServer`。
- `-SkipServer`：跳过服务端日志冒烟。
- `-RunClient`：构建完成后启动一次 `runClient`，**不做窗口聚焦、不发送按键、不自动输入命令**；用户自己完成 `/maxy selftest` 和 persisttest 后关闭游戏。
- `-ServerTimeoutSeconds`：服务端冒烟超时，默认 300 秒。
- `-ClientTimeoutSeconds`：`-RunClient` 会话最长等待，默认 1800 秒。

脚本只读源码，不改源码；运行时会写自己的日志和报告：

```text
run/logs/ensemble-test-report.txt
run/logs/ensemble-compile.log
run/logs/ensemble-unit-test.log
run/logs/ensemble-gametest.log
run/logs/ensemble-build.log
run/logs/ensemble-server.log
```

报告包含每层 `PASS/FAIL/SKIP/MANUAL`、失败日志片段和手动客户端步骤。自动化层有 `FAIL` 时脚本退出码为 1。

服务端冒烟需要 `run/eula.txt` 已写入 `eula=true`。如果该文件缺失或未接受，脚本会把 L2 标记为 `SKIP` 并给出提示，不会代替用户同意 EULA。

## 3. 测试矩阵

| 层 | 命令/入口 | 覆盖 | 通过标准 |
|---|---|---|---|
| L0 单元 | `gradlew compileJava`、`gradlew test`、`gradlew build` | 契约、holder/map/distance/tracking/store/serializer、ColumnStore 纯逻辑 | 编译成功；JUnit `failures+errors=0`；`build` 产出 jar |
| L1 GameTest | `gradlew runGameTestServer` | 1024 维度、section 激活/上限保护、物化/休眠、BE/实体 round-trip、compat 边界、ColumnStore、benchmark 摘要、`/maxy save` 与 persisttest 命令注册 | `All N required tests passed`，当前 `N >= 22`（源码中 22 个 `@GameTest`） |
| L2 服务端 | 脚本启动 `gradlew runServer` 并轮询日志 | 专用服务端能加载 `maxy:maxy_tall` 的 1024 高度 | 日志出现 `MaxY dimension maxy:maxy_tall minBuildHeight=-64 height=1024`；进程树被清理；无 `Failed to load` / `Exception in server tick loop` / `crash report` |
| L3 客户端 | 用户手动 `gradlew runClient`，或脚本 `-RunClient` 只启动客户端 | 真实客户端/集成服务端、section 网络更新、休眠/恢复、compat、load proof、1024 基线 | `/maxy selftest` 最后一行 `MaxY selftest: N passed, 0 failed`；`compatColumns=0`；无 `DUMMY` |
| L4 重启 | 用户手动重启世界/客户端 | 方块、箱子内容、命名僵尸在退出/重进后恢复 | `/maxy persisttest check` 输出 `MaxY persisttest: PASS` |
| L5 负载/基线 | `/maxy benchmark`、`/maxy sections status`、selftest 的 `BENCHMARK` 行 | 单列激活上限、guard 命中、随机刻调用、tick 耗时 | `maxPerColumn < sectionsCount`；`guardHits` 可大于 0，属于保护行为 |

L3/L4 是**用户手动步骤**，脚本不会自动判断聊天结果，也不会自动按键或重启客户端。报告里把它们标记为 `MANUAL`，而不是伪造 `PASS`。

## 4. L0：构建与单元测试

脚本默认执行：

```powershell
.\gradlew.bat compileJava --console=plain
.\gradlew.bat test --console=plain
.\gradlew.bat build --console=plain
```

通过标准：

- `compileJava` 无错误。
- `test` 退出码 0；`build/test-results/test/*.xml` 中 `failures + errors = 0`。
- `build` 成功产出 jar。

失败采集：

- `build/reports/tests/test/index.html`
- `build/test-results/test/*.xml`
- `run/logs/ensemble-compile.log`
- `run/logs/ensemble-unit-test.log`
- `run/logs/ensemble-build.log`

## 5. L1：GameTest

```powershell
.\gradlew.bat runGameTestServer --console=plain
```

通过标准：

- 日志出现 `All N required tests passed :)`。
- 脚本自动统计 `src/main/java/com/maxy/gametest` 下 `@GameTest(` 的数量，当前为 22；`N` 不得小于该数量。
- 不允许出现 `Required tests failed` 或测试异常堆栈。

S5 新增覆盖：

- `saveAndPersistCommandsAreRegistered`：`/maxy save`、`/maxy persisttest setup|check|clear` 已注册且可执行；`/maxy` 接受权限 2、拒绝权限 1；persist 场景固定为 3 钻石和 `maxy-persist-zombie`。
- 现有 `columnStoreWrapsVanillaMetadataWithoutCompat`：`ColumnStore` 读取 heightmap/structure starts/references/biomes/attachment holder 与 vanilla 一致，且不触发 `getSections()` 兼容模式。
- 现有 `benchmarkSummaryReportsRuntimeCounters`：`/maxy benchmark` 摘要包含 `sectionsCount`、`maxPerColumn`、`lastTickNanos`、随机刻计数、`compatColumns`、`guardHits` 和 `baseline1024`。

persisttest 的场景搭建、保存和重启验证需要真实玩家和世界重启，无法在无玩家的 GameTest 中完整执行；因此 L1 只覆盖命令注册、权限和固定场景常量，真实的 setup → 重启 → check 由 L4 手动覆盖。

失败采集：

- `run/logs/latest.log` 中 `GAME TESTS` 之后的内容。
- `run/logs/ensemble-gametest.log`。
- 失败测试名、坐标和断言消息（GameTest 会打印）。

## 6. L2：服务端日志冒烟

脚本默认执行（需要 `run/eula.txt` 已接受）：

1. 记录 `run/logs/latest.log` 当前长度。
2. 启动 `gradlew runServer --console=plain`，输出重定向到 `run/logs/ensemble-server.log`。
3. 轮询新增日志，等待 `MaxY dimension maxy:maxy_tall minBuildHeight=-64 height=1024`。
4. 找到标记后清理整个 Gradle/Java 进程树。
5. 检查新增日志中是否出现 `Failed to load`、`Failed to start`、`Exception in server tick loop` 或 `crash report`。

通过标准：

- 在超时前看到 1024 维度启动标记。
- 没有上述错误。
- 脚本结束后没有本次启动残留的进程树。

失败采集：

- `run/logs/ensemble-server.log`
- `run/logs/ensemble-server-stderr.log`
- `run/logs/latest.log`
- 报告中的失败片段

## 7. L3：客户端 `/maxy selftest`（用户手动）

脚本默认只打印提示，不启动客户端。用户执行：

```powershell
.\gradlew.bat runClient --console=plain
```

进入任意已加载世界后输入：

```text
/maxy selftest
```

等待约 10-15 秒（按服务器 tick 推进），期间人物会被固定在测试区，不要移动、跳跃或传送。

通过标准：

- 聊天栏最后一行 `MaxY selftest: N passed, 0 failed`。
- `compatColumns=0`。
- 日志中无 `DUMMY`。
- 自测开始到 summary 之间无 `ERROR`。
- `BENCHMARK ... maxPerColumn=X/Y ...` 中 `X < Y`。

常见失败点：

- 测试区附近有玩家：命令会要求先离开测试区。
- 世界未加载 `maxy:maxy_tall`：先确认维度注册和世界启动正常。
- `SKIP` 表示对应特性开关关闭，不是失败。

## 8. L4：重启持久化（用户手动）

命令（权限 2，玩家执行）：

```text
/maxy persisttest setup
/maxy persisttest check
/maxy persisttest clear
```

设计：

- 固定测试区：`maxy:maxy_tall` 的 `(12008, 500, 12008)`。
- `setup`：
  - 加载测试区块并激活对应 section。
  - 放置一个石头方块（`12008, 500, 12008`）。
  - 在石头上方放置箱子，槽位 0 放 **3 颗钻石**。
  - 在箱子上方生成一只 CustomName 为 `maxy-persist-zombie` 的僵尸，固定 UUID、无 AI、无重力、持久化、无敌。
  - 调用 `saveEverything(true, true, true)`。
  - 维度未加载或保存返回 false 时立即输出 `FAIL`，不会进入 check。
  - 成功后输出：`MaxY persisttest: setup complete, restart world then run /maxy persisttest check`。
- 重启世界或客户端。
- `check`：
  - 加载同一测试区，验证石头、箱子、箱子内 3 颗钻石、命名僵尸。
  - 只执行一次验证，不循环重试；实体加载等待有 2 秒上限，只是等待异步加载，不重复判定。
  - 全部存在输出 `MaxY persisttest: PASS`。
  - 缺失时输出 `MaxY persisttest: FAIL missing: ...`，列出每个缺失项。
  - 如果在同一个服务器会话内 setup 后立刻 check，会输出 `FAIL world was not restarted after setup`，避免把内存中的场景误报为重启后恢复。
- `clear`：
  - 清空箱子内容，移除石头、箱子、命名僵尸。
  - 调用 `saveEverything(true, true, true)`；保存失败输出 `FAIL`。
  - 成功后输出 `MaxY persisttest: clear complete`。

不需要 `/save-all`。如果用户想额外手动保存，使用 `/maxy save`。

## 9. L5：负载与基线

命令：

```text
/maxy benchmark
/maxy sections status
```

`/maxy benchmark` 输出当前维度：

- `sectionsCount`
- `active`
- `maxPerColumn=X/Y`
- `columnsAtCapacity`
- `guardHits`
- `compatColumns`
- `lastTickNanos` / `lastTickMs`
- `randomTickCalls` / `randomTickSections`
- `baseline1024=yes/no`
- `maxVerticalRadius`

1024 基线（`minY=-64, height=1024`）预期：

- `sectionsCount=64`
- `maxVerticalRadius=31`
- `maxPerColumn <= 63`（硬上限 `sectionsCount - 1`）
- 单视图下 `maxPerColumn` 约等于 `2 * min(viewDistance, 31) + 1`，不应随总高度增长到整列。

通过标准：

- `maxPerColumn < sectionsCount`。
- `guardHits` 可以为 0；多视图/强制加载时允许增加，这是保护行为。
- `compatColumns` 正常流程应为 0；执行过 `getSections()` 兼容列后允许短期非 0，但 selftest 结束时必须回到 0。

## 10. ColumnStore 只读契约

`com.maxy.section.store.ColumnStore` 只包装 vanilla `LevelChunk`：

- `getHeightmap(Heightmap.Types)`：返回 vanilla 已存在的 heightmap；不存在返回 `null`，不创建。
- `getHeight(Heightmap.Types, x, z)`：委托 `ChunkAccess.getHeight`。
- `getStructureStarts()` / `getStructureReferences()`：返回 vanilla 的 map 视图。
- `getSection(sectionY)` / `getBiomes(sectionY)` / `getBiomeAt(x, y, z)`：按 section 读取，不物化整列。
- `getAttachmentHolder()` / `hasAttachments()` / `getAttachment(type)`：暴露 NeoForge column attachments，读取已有值不主动创建默认值。
- `getChunk()` / `chunkKey()` / `getMinSection()` / `getMaxSection()` / `getSectionsCount()`：兼容查询。

约束：

- 不迁移 heightmap/structure/biome/attachment 底层存储。
- 不调用 `LevelChunk.getSections()`，除非调用方显式进入兼容模式。
- `SectionRuntime` 暂不强制切换到 `ColumnStore`；S2 再接入。
- 不修改 `SectionStorage` / `SectionSerializer` / `SectionData` / `SectionStore` / `SectionRuntime` 的存储语义。

## 11. 失败处理原则

- 任一层 `FAIL` 时先保留报告和关键日志，不要继续做后续层的边界测试。
- L3/L4 手动步骤失败时最多重试一次；不要无限重启。
- 不伪造 `PASS`：persisttest 标记不存在时输出 `FAIL`，同会话 check 输出“未重启”失败。
- 提交问题时附上 `run/logs/ensemble-test-report.txt` 和对应日志片段。
