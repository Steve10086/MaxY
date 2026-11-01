# MaxY Ensemble 测试计划（P0-P2）

适用基线：NeoForge 21.1.265 / Minecraft 1.21.1 / Java 21。

## 1. 重要：不要使用 `/save-all`

原版 `/save-all` 命令存在，但 `SaveAllCommand` 要求权限等级 4；测试玩家通常只有 `/maxy` 需要的等级 2，因此客户端会显示未知命令。

统一使用：

- `/maxy save`：权限 2，内部调用 `server.saveEverything(true, true, true)`。
- `/maxy persisttest setup|check|clear`：权限 2，内部同样调用 `saveEverything`。

不要把 `/save-all` 写入验收步骤或自动化脚本。

## 2. 运行入口

默认只跑构建、单测、GameTest、构建产物和服务端日志冒烟，不启动客户端、不发送按键：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ensemble-test.ps1
```

只跑构建、单测和 GameTest：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\ensemble-test.ps1 -SkipServer
```

可选参数：`-SkipBuild`、`-SkipUnitTests`、`-SkipGameTests`、`-SkipServer`、`-RunClient`。`-RunClient` 只启动客户端，不自动输入命令。

报告写入 `run/logs/ensemble-test-report.txt`，各层日志在同目录 `ensemble-*.log`。

## 3. 测试矩阵

| 层 | 命令/入口 | 覆盖 | 通过标准 |
|---|---|---|---|
| L0 单元 | `gradlew compileJava`、`test`、`build` | 契约、holder/map/distance/tracking/store/serializer/ColumnStore | 编译成功；JUnit 0 failure/error；jar 产出 |
| L1 GameTest | `gradlew runGameTestServer` | 维度、section 激活/上限、物化/休眠、方块/BE/实体/tick/light 存档 round-trip、compat、ColumnStore、命令注册 | `All N required tests passed`，N 不小于源码中 `@GameTest` 数量 |
| L2 服务端 | 脚本启动 `gradlew runServer` 并轮询日志 | 专用服务端加载 `maxy:maxy_tall`，高度 1024 | 日志出现 `MaxY dimension maxy:maxy_tall minBuildHeight=-64 height=1024`；无启动异常；进程清理 |
| L3 客户端 | 用户手动 `runClient` 后 `/maxy selftest` | 真实客户端、section 网络更新、休眠/恢复、compat、load proof | 最后一行 `MaxY selftest: N passed, 0 failed`；`compatColumns=0`；无 `DUMMY` |
| L4 重启 | 用户手动 `/maxy persisttest setup` → 重启世界 → `check` | section 存档、箱子内容、命名僵尸跨重启 | `Maxy persisttest: PASS` |
| L5 负载 | `/maxy benchmark`、`/maxy sections status`、`/maxy loadtest [count]` | 单列激活上限、guard、tick/随机刻计数、实体负载移出/移回对比 | `maxPerColumn < sectionsCount`；`guardHits` 可大于 0；loadtest 最后输出 `MaxY loadtest: PASS` |

L3/L4 是用户手动步骤；脚本在报告中标记为 `MANUAL`，不伪造 PASS。

## 4. L0：构建与单测

脚本默认执行：

```powershell
.\gradlew.bat compileJava --console=plain
.\gradlew.bat test --console=plain
.\gradlew.bat build --console=plain
```

失败时查看 `build/reports/tests/test/index.html`、`build/test-results/test/*.xml` 和 `run/logs/ensemble-*.log`。

## 5. L1：GameTest

```powershell
.\gradlew.bat runGameTestServer --console=plain
```

通过标准：出现 `All N required tests passed :)`，N 不小于 `src/main/java/com/maxy/gametest` 中 `@GameTest(` 的数量；不允许 `Required tests failed` 或异常堆栈。

当前覆盖包括：

- 契约与 `SectionLevel` 对照。
- 维度、section 激活、column 上限、多视图补位。
- 方块/BE/实体/tick/light 独立 section 存档 round-trip。
- 保存路径不整列恢复。
- `getSections()` 兼容边界、初始区块包不触发 compat。
- ColumnStore 只读视图。
- `/maxy save`、`/maxy persisttest` 命令注册与权限。

## 6. L2：服务端日志冒烟

脚本启动 `gradlew runServer`，等待 `MaxY dimension maxy:maxy_tall minBuildHeight=-64 height=1024`，然后清理进程树并检查：

- 无 `Failed to load`、`Failed to start`、`Exception in server tick loop`、`crash report`。
- 没有本次启动残留的 Java/Gradle 进程。

需要 `run/eula.txt` 已接受；未接受时该层为 `SKIP`。

## 7. L3：客户端 `/maxy selftest`（手动）

```powershell
.\gradlew.bat runClient --console=plain
```

进入世界后执行 `/maxy selftest`，等待约 10-15 秒（约 200 tick），期间人物会被固定，不要移动、跳跃或传送。

通过标准：

- 最后一行 `MaxY selftest: N passed, 0 failed`。
- `load proof: ... maxPerColumn=X/Y ...` 中 `X < Y`。
- `compatColumns=0`。
- 日志无 `DUMMY block entity` 警告。
- 测试结束玩家回到原位。

## 8. L4：重启持久化（手动）

```text
/maxy persisttest setup
（重启世界/客户端）
/maxy persisttest check
/maxy persisttest clear
```

`setup` 在 `maxy:maxy_tall (12008, 500, 12008)` 放置石头、装 3 钻石的箱子和 `maxy-persist-zombie`，然后调用 `saveEverything`；保存失败会立即 FAIL。

`check` 验证石头、箱子、3 钻石、命名僵尸；同一会话内直接 check 会提示“未重启”，避免内存误报。

`clear` 清理测试区并保存。

## 9. L5：负载与基线

```text
/maxy benchmark
/maxy sections status
```

`/maxy benchmark` 输出：`sectionsCount`、`active`、`maxPerColumn=X/Y`、`columnsAtCapacity`、`guardHits`、`compatColumns`、`lastTickNanos`、随机刻计数、`baseline1024`、`maxVerticalRadius`。

1024 基线预期：

- `sectionsCount=64`
- `maxVerticalRadius=31`
- `maxPerColumn <= 63`（硬上限 `sectionsCount - 1`）
- 单视图下约 `2 * min(viewDistance, 31) + 1`，不随总高度增长到整列

通过标准：`maxPerColumn < sectionsCount`；正常流程 `compatColumns=0`；`guardHits` 增加属于多视图保护行为。

### 9.1 实体负载直观对比 `/maxy loadtest [count]`

```text
/maxy loadtest
/maxy loadtest 2000
```

- 权限 2，只能由玩家执行；`count` 默认 500，范围 1..2000，超出范围会自动 clamp 并在聊天栏提示。
- 测试区固定在 `maxy:maxy_tall (14008, 500, 14008)`，使用 `TicketType.START` 强制加载测试 chunk，并用临时 view/玩家 pin 激活测试 section。
- 命令在测试 section 内分散召唤 `count` 只 `maxy-loadtest-zombie`（NoAI、NoGravity、PersistentRequired、Invulnerable），依次执行：
  - WARMUP：pin 玩家、召唤实体，等待约 20 tick。
  - MEASURE_ACTIVE：采样 40 tick，记录 active 实体数和 section 激活状态。
  - TELEPORT_OUT：移除临时 view，把玩家传到同 x/z、至少 200 格下方（大于当前视距对应的 section 垂直半径），等待实体提取。
  - MEASURE_OUT：采样 40 tick，记录移出后的实体数和 section 状态。
  - TELEPORT_BACK / MEASURE_RESTORED：移回测试区，等待并采样恢复后的实体数和 section 状态。
  - CLEANUP：删除测试实体、恢复平台、移除 view、释放 ticket、把玩家送回原位。
- tick 耗时来自 `ServerTickEvent.Pre/Post` 的真实 `System.nanoTime()` 差值，不是固定 50ms；只在 40 tick 测量窗口内采样，平时不采样。

输出示例（`avgTickMs` 因机器性能不同，仅用于对比，不是 PASS 条件）：

```text
[MaxY loadtest] PASS active: entities=500 sectionActive=true avgTickMs=3.412
[MaxY loadtest] PASS moved-out: entities=0 sectionActive=false avgTickMs=0.987
[MaxY loadtest] PASS restored: entities=500 sectionActive=true avgTickMs=3.388
MaxY loadtest: PASS
[MaxY loadtest] count=500 active: entities=500/500 sectionActive=true avgTickMs=3.412; moved-out: entities=0 sectionActive=false avgTickMs=0.987; restored: entities=500/500 sectionActive=true avgTickMs=3.388; load proof: maxPerColumn=21/64 columnsAtCapacity=0 compatColumns=0 guardHits=0
```

PASS 标准：active 实体数等于 `count` 且 section 激活；moved-out 实体数为 0 且 section 未激活；restored 实体数等于 `count` 且 section 重新激活。任一步异常会记录 FAIL 并仍进入 CLEANUP，不会无限重试。

## 10. 失败处理

- 任一自动化层 FAIL 时保留报告和日志，不继续做后续边界测试。
- L3/L4 手动步骤失败时最多重试一次，不要无限重启。
- 不伪造 PASS：persisttest 标记不存在时输出 FAIL。
- 提交问题时附 `run/logs/ensemble-test-report.txt` 和对应日志片段。
