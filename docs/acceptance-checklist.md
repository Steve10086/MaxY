# MaxY P0-P2 游戏内验收清单

适用基线：提交 `0c48102`（`Complete P2 section compat, forced chunks, and view safety`）。
环境：NeoForge 21.1.265 / Minecraft 1.21.1 / Java 21。

## 0. 启动前

- [ ] `.\gradlew.bat build` 成功，产物为 `build/libs/maxy-0.1.0.jar`。
- [ ] `.\gradlew.bat test` 通过（当前 76 个单测）。
- [ ] `.\gradlew.bat runGameTestServer` 通过（当前 9 个 GameTest）。
- [ ] 启动客户端：`.\gradlew.bat runClient`；或把 jar 放入 NeoForge 1.21.1 客户端。
- [ ] 日志出现 `MaxY mixins active`，且没有 `Mixin apply failed`。
- [ ] 配置文件位于 `run/config/maxy-common.toml`（正式实例为 `config/maxy-common.toml`）。

建议先备份测试世界。以下测试会放置/删除方块、实体和方块实体。

## 1. P0：契约、维度、测量、观察工具

### 1.1 1024 高度维度

- [ ] 进入世界后执行 `/maxy dim`。
- [ ] 预期：传送到 `maxy:maxy_tall` 的 `(0.5, 128, 0.5)`。
- [ ] F3 可见当前维度为 `maxy:maxy_tall`，Y 坐标为 128。
- [ ] 执行 `/maxy sections status`，输出包含 `columns=`、`active=`、`lastTick=`、`randomTickCalls=`。
- [ ] 服务端日志包含：`MaxY dimension maxy:maxy_tall minBuildHeight=-64 height=1024`。

### 1.2 契约对照

- [ ] `runGameTestServer` 的 `contractsMirrorVanilla` 通过（说明 `SectionStatus`/`SectionLevel`/`FullSectionStatus`/`SectionPosKey` 与 vanilla 一致）。
- [ ] 该测试失败时，不要继续验收 P1/P2，先修契约。

### 1.3 自由相机

- [ ] 按 `F6` 开启自由相机；action bar 显示 `MaxY free camera: ON`。
- [ ] WASD 移动，`Space` 上升，`Shift` 下降，按住疾跑键加速。
- [ ] 鼠标仍可转向。
- [ ] 再按 `F6` 关闭；action bar 显示 `OFF`。
- [ ] F3 左侧出现 `MaxY freecam`、`MaxY player section`、`MaxY view sections`、`MaxY loaded chunks`。

### 1.4 section 边界调试渲染

- [ ] 编辑 `maxy-common.toml`，设置 `debugSectionBorders=true`，重启客户端。
- [ ] 预期：相机周围水平/垂直半径 2 内的非空 section 显示青色线框。
- [ ] 关闭开关后线框消失。

### 1.5 tick 测量

- [ ] 在 `maxy:maxy_tall` 中静止，执行 `/maxy sections status` 两次。
- [ ] `lastTick` 应远小于 `sectionTickBudgetMs`（默认 5ms）；`randomTickCalls`/`randomTickSections` 随 tick 增长。
- [ ] 上下移动后 `active` 变化，但单个活动 section 的成本不应随总高度增长。

## 2. P1：section 生命周期骨架

### 2.1 玩家周围激活集合

- [ ] 默认配置 `sectionActivationRadiusXz=4`、`sectionActivationRadiusY=4`。
- [ ] 在维度中间高度静止，执行 `/maxy sections status`。
- [ ] 预期 `active` 接近 `(2*4+1)^2*(2*4+1) = 729`（边缘 clamp、未加载列、重叠视图会略少）。
- [ ] 执行 `/maxy sections dump`，输出最多 100 个活动 section 坐标。
- [ ] 向一个方向移动 16 格以上，再次 `status`：`active` 保持在同一量级，坐标集合发生移动。
- [ ] 传送到世界顶部/底部附近，`active` 不应包含 `y < minSection` 或 `y >= maxSection` 的 section。

### 2.2 一致性检查

- [ ] 执行 `/maxy sections verify`。
- [ ] 预期：`MaxY: OK, no section lifecycle issues found.`。
- [ ] 若报告问题，记录输出和 `run/logs/latest.log`。

### 2.3 方块 section 物化/反物化

准备：在 `maxy:maxy_tall` 的高处（例如 Y=500）找一个区块，确保附近没有其他玩家/强制加载。

- [ ] 执行 `/setblock ~ 500 ~ minecraft:stone`，确认石头可见。
- [ ] 执行 `/maxy sections status`，记录当前活动 section。
- [ ] 用 `/tp` 或自由相机离开该 section 超过垂直半径（默认 4 个 section，即 64 格），但保持区块加载。
- [ ] 预期：该 section 变为非激活；`/maxy sections dump` 不再包含该坐标。
- [ ] 用自由相机观察该位置：方块应读作空气/不可见（section 已反物化）。
- [ ] 返回该位置（进入半径内），等待 1-2 tick。
- [ ] 预期：石头恢复可见；`/maxy sections verify` 仍为 OK。
- [ ] 在反物化后的空 section 中再放一个不同方块（例如 `minecraft:dirt`），再激活；预期石头和泥土都在（P2g 合并逻辑）。

### 2.4 保存/重载

- [ ] 在高处放置石头、箱子、火把等。
- [ ] 执行 `/save-all`。
- [ ] 退出世界并重新进入（或重启服务端/客户端）。
- [ ] 返回同一位置：方块、方块实体、实体应恢复。
- [ ] 执行 `/maxy sections verify`，应为 OK。

### 2.5 `getSections()` 兼容模式

- [ ] 站在一个已加载的 column 上，执行 `/maxy sections compat`。
- [ ] 预期：输出 `compat=true`，`/maxy sections status` 的 `compatColumns` 增加。
- [ ] 该 column 的所有 section 保持物化；移动到远处后，该 column 不应再被反物化（直到区块卸载）。
- [ ] 重新进入世界后，兼容标记清除（`compatColumns` 回落）。
- [ ] 注意：兼容模式会放弃该 column 的高度解耦成本，这是设计 10.2 的预期边界。

### 2.6 强制加载区块

- [ ] 在高处执行 `/forceload add ~ ~`。
- [ ] 移开玩家，执行 `/maxy sections status`：`forcedViews` 增加，该列所有 section 处于激活状态。
- [ ] 执行 `/maxy sections dump`，应包含该列各 Y 的 section。
- [ ] 执行 `/forceload remove ~ ~`，等待 1-2 tick。
- [ ] 预期：`forcedViews` 回落，该列不再激活（除非玩家视图覆盖）。
- [ ] 注意：forced chunk 当前按整列激活，成本随总高度增长；这是已知 demo 取舍。

## 3. P2：Column/Section 数据与生命周期

### 3.1 方块实体迁移

- [ ] 在高处放置箱子，放入 3 个钻石。
- [ ] 离开该 section 超过垂直半径，保持区块加载。
- [ ] 预期：箱子方块和方块实体不可见/不可交互；`/maxy sections dump` 不再包含该 section。
- [ ] 返回并等待 1-2 tick：箱子恢复，钻石数量仍为 3。
- [ ] 用 `/data get block <x> <y> <z>` 检查箱子 NBT。

### 3.2 实体迁移

- [ ] 在高处执行：
  `/summon minecraft:zombie ~ 500 ~ {CustomName:'"maxy-test-zombie"',PersistenceRequired:1b,NoAI:1b,NoGravity:1b}`
- [ ] 确认僵尸存在。
- [ ] 离开该 section 超过垂直半径。
- [ ] 预期：僵尸从客户端消失/不再 tick；`/maxy sections status` 的 `store` 计数增加。
- [ ] 返回并等待 1-2 tick：僵尸恢复，CustomName 仍为 `maxy-test-zombie`，没有重复实体。
- [ ] 用 `/kill @e[type=minecraft:zombie,name="maxy-test-zombie"]` 清理。

### 3.3 实体跨 section

- [ ] 在激活 section 边缘生成一个无 AI 僵尸或村民。
- [ ] 用 `/tp` 把它移动到相邻 section，再移回。
- [ ] 预期：实体可见性和 tick 跟随新 section；没有重复/丢失；`/maxy sections verify` 为 OK。

### 3.4 方块实体 ticking

- [ ] 在高处放置熔炉，放入燃料和可熔炼物品。
- [ ] 离开该 section（保持区块加载）。
- [ ] 等待 20-40 tick，返回。
- [ ] 预期：熔炉进度/燃料没有在离开期间继续推进；返回后恢复 ticking。
- [ ] 若熔炉 NBT 在离开期间无法读取，记录为预期（section 已反物化）。

### 3.5 计划刻/流体刻

- [ ] 在高处放置红石中继器/水流等依赖计划刻的装置。
- [ ] 离开该 section 超过半径，等待一段时间，再返回。
- [ ] 预期：未激活期间计划刻被抑制；返回后继续执行，不丢失。
- [ ] 记录是否有积压/延迟；这是已知部分实现（计划刻数据仍在 chunk 级，入口按 section 门控）。

### 3.6 随机刻

- [ ] 在高处放置耕地+小麦种子，或草方块。
- [ ] 离开该 section 超过半径，等待 200 tick 以上，再返回。
- [ ] 预期：未激活期间作物不生长/草不蔓延；返回后恢复随机刻。
- [ ] `/maxy sections status` 的 `randomTickSections` 应只统计激活 section。

### 3.7 光照

- [ ] 在高处放置火把/萤石，观察亮度。
- [ ] 离开再返回，观察光照是否恢复。
- [ ] 预期：section 光照状态会更新；但当前没有独立 per-section 光照存储，可能出现短暂/局部光照不一致。记录现象，不阻塞 P0-P2 验收。

### 3.8 配置开关回归

- [ ] 设置 `sectionLifecycleEnabled=false`，重启。
- [ ] 预期：`active=0`，方块/实体/方块实体保持 vanilla 行为，不再 section 卸载。
- [ ] 设置 `sectionBlockMaterializationEnabled=false`，重启；方块不再物化/反物化，但实体门控仍可工作。
- [ ] 设置 `sectionEntityMaterializationEnabled=false`，重启；实体只保留可见性/tick 门控，不再提取/恢复。
- [ ] 设置 `sectionGetSectionsCompatEnabled=false`，重启；`/maxy sections compat` 返回 disabled。
- [ ] 测试后恢复默认配置并重启。

## 4. 性能与边界

- [ ] 在 `maxy:maxy_tall` 的 Y=-32、128、500、900 分别静止，`/maxy sections status` 的 `active` 应保持同一量级（约 729），不随总高度增长。
- [ ] `lastTick` 应稳定在配置预算内；若持续超预算，记录 `active`、`holders`、`store` 和日志。
- [ ] 远距离传送（例如从 X=0 到 X=10000）后，观察是否有单 tick 卡顿；`SectionTrackingView.difference` 已改为只遍历新旧视图。
- [ ] `/forceload add` 大量区块会按整列激活，可能出现瞬时峰值；记录数量与耗时。
- [ ] 关闭 `debugSectionBorders` 以减少客户端开销。

## 5. 已知边界（不计入 P0-P2 失败）

- P3 完整 3D section 生成（`SectionStep`/`SectionPyramid`/`SectionGenerationTask`、section 级 noise/surface/carvers/features/light/spawn、生成确定性、同 seed 地形对照）尚未实现。当前仍由 vanilla column 生成。
- P4 section 网络包、`ClientSectionCache`、垂直 `RenderSection` 窗口、实体/方块实体 section 同步尚未实现。客户端仍接收 vanilla 整列 chunk 包。
- `SectionStore` 是内存态；持久化依赖 vanilla chunk/entity 保存前的恢复路径，没有独立 section 文件格式。
- 计划刻/流体刻数据仍在 chunk 级，只在入口按 section 门控；没有 `SectionTicks`。
- 光照只有 `updateSectionStatus`，没有 per-section 光照数据迁移。
- 实体乘客/载具、跨维度传送、pending block entity、post-processing 等边缘场景未完整覆盖。
- 兼容模式（`getSections()`）会有意放弃该 column 的高度解耦成本。
- 强制加载区块当前按整列激活，成本随总高度增长。
- 自由相机只改变相机位置，不改变服务端加载范围；观察 section 装卸应移动玩家或使用 `/forceload`。

## 6. 验收记录

| 项目 | 结果 | 备注 |
|---|---|---|
| P0 维度/命令/相机 |  |  |
| P1 激活/物化/保存/兼容/forceload |  |  |
| P2 方块实体/实体/计划刻/随机刻/光照 |  |  |
| 配置开关回归 |  |  |
| 性能/边界 |  |  |
| 发现的问题 |  | 附日志/坐标/命令 |

失败时请附：
- 执行的完整命令
- 坐标与维度
- `/maxy sections status` 和 `/maxy sections verify` 输出
- `run/logs/latest.log` 相关片段
- 是否启用了兼容模式/forceload/其他 mod
