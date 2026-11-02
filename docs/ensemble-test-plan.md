# MaxY Ensemble 测试计划（P0-P2 覆盖层 + R1-R4）

> **非规范/派生状态，目标以 `docs/design.md` 与 `docs/readme.txt` 为准。** 本文只定义测试入口和门禁，不构成设计目标或设计验收。

适用基线：NeoForge 21.1.265 / Minecraft 1.21.1 / Java 21；当前提交 `9f27064`。当前为“原版 column 骨架 + section 覆盖层”，`docs/design.md` 4.3 的生命周期模型尚未决定。测试状态以脚本生成的 `run/logs/ensemble-test-report.txt` 为准，不维护单独 status 文档。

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
| L1 GameTest | `gradlew runGameTestServer` | 维度、section 激活/上限、物化/休眠、方块/BE/实体/tick/light 存档 round-trip、`getSections()` dense 数组不物化、ColumnStore、命令注册 | `All N required tests passed`；N 由脚本动态读取源码 `@GameTest` 数量，当前为 40，不得写死为固定值 |
| L2 服务端 | 脚本启动 `gradlew runServer` 并轮询日志 | 专用服务端加载 `maxy:maxy_tall`，高度 1024 | 日志出现 `MaxY dimension maxy:maxy_tall minBuildHeight=-64 height=1024`；无启动异常；进程清理 |
| L3 客户端 | 用户手动 `runClient` 后 `/maxy selftest` | 真实客户端、section 网络更新、休眠/恢复、load proof；当前 air proxy 模式 | 最后一行 `MaxY selftest: N passed, 0 failed`（当前基线 26/0）；`maxPerColumn < sectionsCount`；无 `DUMMY` |
| L4 重启 | 用户手动 `/maxy persisttest setup` → 重启世界 → `check` | section 存档、箱子内容、命名僵尸跨重启 | `Maxy persisttest: PASS` |
| L5 负载 | `/maxy benchmark`、`/maxy sections status`、`/maxy loadtest [count]` | 单列激活上限、guard、tick/随机刻计数、实体负载移出/移回对比 | `maxPerColumn < sectionsCount`；`guardHits` 可大于 0；loadtest 最后输出 `MaxY loadtest: PASS` |
| R1 | 新增 JUnit/GameTest | SectionMap/SectionHolder/SectionDistanceManager authority、ticket/full status、active 集合派生 | holder 状态是唯一事实来源；`activeCounts`/`activeByChunk` 不再作为状态断言 |
| R2 | 新增 GameTest + 静态门禁 | load-on-access、`getSections()` dense 空占位不物化、删除 `DormantSectionHolder`/read-through | 生产代码零 `DormantSectionHolder`/read-through 分支；无 holder 访问会按需加载 |
| R3 | 新增 GameTest | full status 驱动 entity/BE/tick/light、design 7.1 light、卸载/重载 | 生命周期启停由 holder full status 驱动；light 卸载/恢复符合设计 |
| R4 | 对比矩阵 + 性能/兼容测试 | design 4.3 模型对比、design 9 两模式、design 12 逐条验收 | 对比完成并映射证据后才能声明设计级完成 |

L3/L4 是用户手动步骤；脚本在报告中标记为 `MANUAL`，不伪造 PASS。上述所有 PASS 只代表对应层，不自动代表 `design.md` 12 设计验收。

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

通过标准：出现 `All N required tests passed :)`；N 由脚本动态读取 `src/main/java/com/maxy/gametest` 中 `@GameTest(` 的数量并比较，当前为 40；不允许 `Required tests failed` 或异常堆栈。

当前覆盖包括：

- 契约与 `SectionLevel` 对照。
- 维度、section 激活、column 上限、多视图补位。
- 方块/BE/实体/tick/light 独立 section 存档 round-trip。
- 保存路径不整列恢复。
- `getSections()` 固定返回原版 dense 数组，dormant 位置为空占位且不物化；初始区块包不物化。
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

- 最后一行 `MaxY selftest: N passed, 0 failed`；当前基线为 26/0。
- `load proof: ... maxPerColumn=X/Y ...` 中 `X < Y`。
- 日志无 `DUMMY block entity` 警告。
- 测试结束玩家回到原位。

该层验证的是覆盖层 demo 和 air proxy，不代表 design 9.2 standalone 稀疏渲染或 design 12 完整验收。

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

`/maxy benchmark` 输出：`sectionsCount`、`active`、`maxPerColumn=X/Y`、`columnsAtCapacity`、`guardHits`、`lastTickNanos`/`lastTickMs`、`randomTickCalls`/`randomTickSections`、`holders`、`visible`、`storeSections`、`baseline1024`、`maxVerticalRadius`。

1024 基线预期：

- `sectionsCount=64`
- `maxVerticalRadius=31`
- `maxPerColumn <= 63`（硬上限 `sectionsCount - 1`）
- 单视图下约 `2 * min(viewDistance, 31) + 1`，不随总高度增长到整列

通过标准：`maxPerColumn < sectionsCount`；`guardHits` 增加属于多视图保护行为。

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
[MaxY loadtest] count=500 active: entities=500/500 sectionActive=true avgTickMs=3.412; moved-out: entities=0 sectionActive=false avgTickMs=0.987; restored: entities=500/500 sectionActive=true avgTickMs=3.388; load proof: maxPerColumn=21/64 columnsAtCapacity=0 guardHits=0
```

PASS 标准：active 实体数等于 `count` 且 section 激活；moved-out 实体数为 0 且 section 未激活；restored 实体数等于 `count` 且 section 重新激活。任一步异常会记录 FAIL 并仍进入 CLEANUP，不会无限重试。

## 10. R1-R4 测试层与“禁止旧结构”门禁

R1-R4 尚未完成，以下层先作为目标门禁；当前代码仍包含临时结构，因此不能在 R2 完成前把门禁当作已通过：

- **R1 SectionMap authority**：JUnit/GameTest 断言 holder/ticket/full status 是唯一事实来源；`activeCounts`/`activeByChunk` 只能作为统计快照，不能作为状态判断。
- **R2 no-read-through/no-BitSet**：GameTest 覆盖 `SectionMap.ensureSection` load-on-access、`getSections()` dense 空占位不物化；静态检查生产代码不得出现 `DormantSectionHolder`、read-through 专用分支、`activeCounts`/`activeByChunk` 状态判断。
- **R3 full status lifecycle**：GameTest 覆盖 entity/BE/tick/light 随 holder full status 启停，以及 design 7.1 的 light 卸载/恢复。
- **R4 design acceptance**：design 4.3 对比矩阵、design 9 两种客户端模式、design 12 逐条映射；没有这些证据不得声明设计级完成。

门禁规则：

- 旧结构只允许出现在明确的临时兼容代码/测试中；R2 完成后必须删除。
- 新增代码不得以 `DormantSectionHolder`、BitSet、read-through、`activeCounts` 作为生命周期语义。
- 每次提交后报告以 `run/logs/ensemble-test-report.txt` 为准，不新增 status 文档。

## 11. 失败处理

- 任一自动化层 FAIL 时保留报告和日志，不继续做后续边界测试。
- L3/L4 手动步骤失败时最多重试一次，不要无限重启。
- 不伪造 PASS：persisttest 标记不存在时输出 FAIL。
- 提交问题时附 `run/logs/ensemble-test-report.txt` 和对应日志片段。
