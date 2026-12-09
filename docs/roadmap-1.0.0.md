# MaxY 1.0.0 工程路线

> 派生的计划文档，不是设计目标。目标以 `docs/design.md` 为准；本路线中需要改设计目标的地方（见第 0 节）必须由用户确认后再修订 design。
> 基线：`master` @ `4973716`，版本 `0.1.0-a-1120`，MC 1.21.1 / NeoForge 21.1.265。

## 0. 1.0.0 目标与它和当前设计的冲突

1.0.0 两个支柱：

- **A. 无上下限 Y**：Y 范围与 X/Z 同级；无限向上、无限向下的地形生成；任意高度可放置方块、实体可正常活动。
- **B. 三圈视距**：
  - 内圈 `innerViewDistance`：水平 + 垂直范围内**所有**区段完整生成并加载（唯一完整生成的圈，tick/模拟只发生在这里）；
  - 外圈 `outerViewDistance`（= 原版 view-distance，对应现在的“优先加载”）：只生成并加载**可视**区段；
  - 超距离 `farViewDistance`：只生成**含地表的区段**和其上的**空气区段**；
  - 三圈是互不重叠的环（内圈盒 / 外圈环 / 超距离环），每个区段只按所在环的规则处理。

与 `design.md` 冲突、需要改设计目标的条目：

| design 条目 | 现状 | 1.0 需要 |
|---|---|---|
| 1.2 “不实现物理无限 Y，受 BlockPos 12 位 Y 打包约束” | 非目标 | 改为目标（见 D0） |
| 1.3-9 / 10.2 `getSections()` 返回 `getSectionsCount()` 长度 dense 数组 | 现行契约 | 无限高时不可能（每列数组长度无界），必须改为“列窗口”语义（见 A2） |
| 9.1 客户端 dense `LevelChunkSection[]` + air proxy | 现行兼容模式 | 客户端也要变成相机附近的垂直窗口 |
| 4.6 C4 兼容例外（dense 数组、full light packet、dense mask） | 允许 | 全部要变成窗口化，例外清单需要重写 |
| 4.5 view / simulation 两层 | 现行 | 变为 inner / outer / far 三圈 + simulation |

## 1. 必须先拍板的决策（阻塞 A）

### D0：坐标打包（最大的硬约束）

**已决定（2026-11-22）**：1.0 三坐标限制为 ±1,000,000，沿用 64 位 `asLong` 接口；遵守下文“D0-升级路径”的存档规则，2.0 再考虑 128 位。

原版 `BlockPos.asLong` 是 X 26 位 / Z 26 位 / Y 12 位，正好 64 位。Y 的 ±2048 就来自这里。它不只是存档格式：光照引擎、寻路、流体、POI、tick、网络 `writeBlockPos`、大量 mod（Lithium、C2ME、Sodium 的部分路径）都把 `long` 当方块 key。

**X/Z 保持 ±3000 万、Y 也到 ±3000 万，在 64 位 long 里做不到**（需要 78 位）。可选方案：

| 方案 | X/Z 范围 | Y 范围 | 代价 | 判断 |
|---|---|---|---|---|
| **P1 对称重打包 21/21/21** | ±1,048,575 | ±1,048,575 | `@Overwrite` `BlockPos` 的 pack/unpack 静态方法 + 字节码扫描所有内联了 `PACKED_*` 常量的类；世界边界默认值降到 ~1M；所有维度一起生效 | **推荐**：字面满足“Y 与 X/Z 相同”，改动集中、可验证 |
| P2 非对称 24/16/24 | ±8.3M | ±32,767 | 同 P1 | Y 不算“无限”，只是比现在大 16 倍 |
| P3 128 位坐标（两个 long / 自定义 key） | ±30M | ±30M（需同时加宽 SectionPos） | 见下方 D0-P3 | 可行，工作量最大，性能和 mod 兼容需验证 |
| P4 垂直分片（每 4096 高一个子空间，无缝拼接） | ±30M | 理论无限 | 跨片光照/实体/渲染/红石都要桥接 | 研究级，不进 1.0 |

**D0-P3：128 位坐标的实际范围**（2026-11-22 对 NeoForge 21.1.265 源码与 jar 的扫描，正则统计，偏低估）：

- Java 没有 128 位基本类型，`BlockPos.asLong()` 的返回类型也不能改（所有调用方按 `long` 编译）。做法只能是：把每个使用打包 long 的调用点改成两个 long 或自定义 key（例如 `(long hi, long lo)` 开放寻址表），`asLong` 在可打包范围外**直接抛异常**，让没改到的调用方在测试中崩溃，而不是静默算错（Y 回绕到别的位置）。
- 原版 `BlockPos` 打包用法：约 29 个文件 / 76 处，其中光照引擎 33 处（`world/level/lighting`），其余是 levelgen、寻路、客户端预测、网络编码等。
- 只加宽 BlockPos 不够：`SectionPos.asLong` 是 22/20/22，区段 Y 只有 ±524,288（方块 ±8.4M）。Y 要到 ±30M 需要区段 Y 22 位，SectionPos 也超 64 位。原版 SectionPos 打包用法约 38 个文件 / 132 处（光照 43、实体区段存储 19、ChunkMap 14、POI 10、区块存储 10），MaxY 自身 58 个文件（`SectionPosKey` 同布局）。
- 折中：BlockPos 改 128 位、SectionPos 不动 → Y ±8.4M、X/Z ±30M，改动量约为全加宽的 1/3。
- mod：Sodium 0.6.13 有 5 个类用打包 BlockPos（光照缓存、`RenderSectionManager` 等），Iris 0；compat 集只有 Lithostitched 1 个类。未测的性能 mod（Lithium、C2ME）预计命中最多。
- 性能：光照引擎是热点，long 队列/集合换成双 long 结构要有基准测试，目标退化 < 10%。
- 存档/网络：新世界格式，双端都装 MaxY，`writeBlockPos` 改为两段编码即可。
- 估算：BlockPos 128 位 +3-4 周；再加宽 SectionPos（含 MaxY 自身）+4-6 周。

**D0-升级路径：1.0 用 64 位 long，2.0 再上 128 位**（2026-11-22 扫描结论）：

- 1.0 存档中的打包坐标都在 1.0 的打包范围内，旧布局 → 新类型是无损纯函数转换，前提是 1.0 的布局冻结并写入存档版本号（`level.dat` 里记录 MaxY 格式版本 + 打包布局 id）。
- 2.0 保留 1.0 布局作为“短格式”：范围内的坐标 `asLong()`/`BlockPos.of(long)` 结果不变，只有超出范围时才走双 long。这样 1.0 存档里的 long（含第三方 mod 自己存的）原样可读，无需转换。
- 实际落盘的打包坐标很少：
  - MaxY：`SectionSerializer` 的 `pos`（SectionPos，只用于一致性校验）；区域文件按“区段 Y 目录 + x/z 槽位”存，不依赖打包；`column_key` 是 ChunkPos；post-processing 是区段内局部坐标。
  - 原版：BlockPos 基本以 int 数组 / x,y,z 落盘；只有 NeoForge `LevelChunkAuxiliaryLightManager` 存了 `pos.asLong()`。
  - 第三方 mod：可能自己存 `asLong`，靠“短格式不变”兼容。
- 打包值参与随机种子的地方：`TheEndGatewayBlockEntity`（末地折跃门外岛放置）、`TrialSpawnerData`。短格式不变则结果不变。
- 1.0 必须遵守的约束：MaxY 新代码落盘一律存 x/y/z 分量或带版本号，不新增 `asLong` 落盘点。
- 若 1.0 选 P1（21/21/21），2.0 的短格式就是 21/21/21，而不是原版 26/12/26；不能在 2.0 换回原版布局，否则 mod 存档里的 long 会解错。

`SectionPos.asLong`（22/20/22）在 P1 下不用改：区段坐标只要 17 位。
`ChunkPos` 不变。双端都装 MaxY，网络编码改了也一致（design 已声明不兼容原版客户端）。存档只支持新世界（design 8.3），不需要迁移。

### D1：无限方向的“内容”

**已决定（2026-11-23）**：向下按下文推荐（DeepBands + 低频噪声）；向上默认空气；到达 ±1,000,000 时按原版的边界处理（不再加不可破坏边界方块）。具体行为在实现时对照反编译源码确认。

- 向下：推荐沿用 W2 的 `DeepBands` 思路（深层矿物/特征/熔岩按周期重复），加上低频噪声做大尺度变化，保证任意深度单区段生成 O(1)。
- 向上：推荐默认空气（可放方块），由数据包/世界类型决定是否在高空生成内容（W1 分层就是先例）。
- 打包极限（±1,048,575）处：推荐一层不可破坏的边界方块 + 现有 2048 噪声范围限制同类处理（取消移动、留在原地）。

### D2：超距离圈的垂直范围

玩家在 y=-500000 时远处地表不可见。推荐：超距离只在 `|地表 Y - 相机 Y| ≤ farVerticalDistance` 的列上生成，否则跳过。

## 2. 支柱 A：无上下限 Y

当前实现已经做到“内部逻辑高度无关”（design 4.6 C1-C3，P3 的 O(height) 修复）。剩下的全是**原版 facade 按世界高度分配/循环**的地方，以及 BlockPos 打包。原则：**先把所有按高度分配的东西窗口化，最后才放开高度**；放开之前每一步都能在现有 1024/2048 世界上回归。

### A1 坐标打包（D0 已定：±1,000,000）

- 原版 `BlockPos` 的位宽不是编译期常量：`PACKED_X_LENGTH = 1 + log2(smallestEncompassingPowerOfTwo(30000000))`，`PACKED_Y_LENGTH = 64 - X - Z`，所有 pack/unpack/offset 都读这些静态字段，其他类不会内联。所以重打包 = 在 `BlockPos` 静态初始化里把 `30000000` 改成 `1000000`（X/Z 21 位 ±1,048,575，Y 自动得到 22 位 ±2,097,151），调用方零改动。需要 spike 确认 MaxY 的 mixin 能在 `BlockPos` 首次加载前生效，不行就用 NeoForge coremod。
- 连带自动变化：`DimensionType.BITS_FOR_Y = BlockPos.PACKED_Y_LENGTH`，`MIN_Y/MAX_Y` 随之放大到约 ±2,097,000，原版高度校验上限自动放开。
- 原版里唯一自带布局的是光照的 `SpatialLongSet.InternalMap`（自己按 25/14/25 切位），它只把每个分量最低 2 位当分组 key，打包/解包互逆，与实际布局无关，不用改。
- 必须做的逻辑限制：三轴都在 ±1,000,000 处截断（X/Z 超过 ±1,048,575 会回绕到别处）。`Level.isInWorldBounds` / `isInSpawnableBounds` / `isOutsideBuildHeight`、`Level.MAX_LEVEL_SIZE`、`WorldBorder` 上限、`ServerGamePacketListenerImpl` 的坐标夹取、`/tp` 参数范围 / `isInSpawnableBounds` / `isOutsideBuildHeight`、`WorldBorder` 上限、`ServerGamePacketListenerImpl` 的坐标夹取、`/tp` 参数范围改到新极限。
- 工具：`scripts/` 下加一个对 `run/mods` 所有 jar 的字节码扫描，找出不经 `BlockPos` 方法、自己对打包 long 做移位/掩码的代码（只有这类需要改），逐个处理或列入不兼容名单。已扫：Iris 0；Sodium 5 个类引用打包 BlockPos，需确认是否只调方法；compat 集只有 Lithostitched 1 个类。Lithium、C2ME 待扫。
- 存档规则（见 D0-升级路径）：`level.dat` 写 MaxY 格式版本 + 打包布局 id；新代码落盘不新增 `asLong`。
- 已做（2026-12-06）：`MaxYSaveFormat` + `PrimaryLevelDataFormatMixin`：`level.dat` 的 `Data` 里写 `maxy_format = {version: 1, pack_layout: "x21y22z21"}`（布局由 `BlockPos.PACKED_Y_LENGTH` 推出）；读取时版本比当前新或布局不同则拒绝加载（`IllegalStateException`，说明原因），没有该条目的存档（这个版本之前保存的）按当前格式读，写日志警告，下次保存补上。专用服务器实测：无条目的存档 → 警告并写入；再启动无警告；把布局改成 `x26y12z26` 的副本 → 拒绝。`SaveFormatGameTests` 覆盖写入、读回、较新版本和不同布局。
- 验收：GameTest 在 x/y/z = ±1,000,000 往返 `asLong`/`of`；光照、流体、POI、方块 tick、网络方块更新在极限坐标正确。

**A1 实现（2026-11-29）**：
- `BlockPosPackMixin` 把 `BlockPos` 静态初始化里的 30000000 改成 `CoordinateLimits.LIMIT`（1,000,000）：X/Z 21 位、Y 22 位，`DimensionType.MAX_Y`/`MIN_Y` 随之约为 ±2,097,000。
- 其余 30M、20M 的边界统一成同一个数：`Level`（`isInWorldBoundsHorizontal`、`getHeight`、`isOutsideSpawnableHeight`）、`LevelReader.getMaxLocalRawBrightness`、`/forceload`、`WorldBorder` 的绝对最大半径、`MinecraftServer.getAbsoluteMaxWorldSize` 与 `max-world-size`、`ServerGamePacketListenerImpl` 的位置钳制、`Entity.absMoveTo`、`Player.tick`。
- 副作用与处理：原版 `y` 密度函数用 `MIN_Y*2`、`MAX_Y*2` 构造，会和数据文件（-4064、4062）不一致，使 `matchesVanilla` 失败并关掉原版 overworld 的列窗口，`NoiseRouterDataYMixin` 把它固定为原版范围；GameTest 服务器把测试起点随机放在 ±15M，`GameTestSpawnRangeMixin` 缩到 ±500,000。
- 验证：新增 3 个 GameTest（21/22/21 位往返在 ±1,000,000 的三个轴、维度高度上限、边界与世界边界）；全量 GameTest 185 项，只有 `viewStepsAcrossBoundaryWithoutReloadingSections` 间歇失败（关掉重打包对照也会失败，不是 A1 引入）；abyss walk PASS、无异常；`scan-packed-longs.py` 对 MaxY 自身的 6 个标记类逐个看过（`BlockPos` 都经 `asLong`/`of`，其余是 SectionPos、ChunkPos、区段内局部的 short），对 Sodium 3 个类（只涉及 SectionPos，布局不变）、Iris 0 个，没有自己拆 `BlockPos` 的代码。
- 极限坐标专项测试（`CoordinateExtremeGameTests`，水平方向 ±(1,000,000 - 56) 附近各一个角、正负混合一个、原点附近一个对照；Y 取维度内的 100）：块光（荧石旁亮度 14）、方块 tick（沙子落到平台）、POI（`getInRange` 找得到）、流体读取与流体 tick 的调度（`LevelTicks` 保留）、`ClientboundBlockUpdatePacket` 与 `writeBlockPos` 的往返，全部通过。水平扩散（水从水源流向旁边）没有断言：它在原点附近的对照里也不扩散，所以无法说明位置的影响，原因没有查。竖直方向的极限需要一个那么高的维度，等 Y 放开后补。
- 编写这些测试时的发现：MaxY 的区段只在某个视图使其活动时才会点亮、计算 tick，测试必须先 `updateView` 并 `tick()`；原版的 `ThreadedLevelLightEngine.runLightUpdates()` 不能在服务器线程直接调用（"Ran automatically on a different thread!"）。
- 未做：竖直方向的极限测试；`SectionPos` 的 Y 是 20 位（±524,288 个区段，方块 ±8.4M），够 1.0；Lithium、C2ME 的扫描；Y 的实际放开（`DimensionType` 高度、噪声窗口之外生成）。

**高度曲线（2026-12-02，服务端，无客户端）**：
- 方法：`scripts/make-height-world.py` 用 Abyss World 模板生成 `Abyss H<高度>`（数据包里的维度类型 `maxy:abyss_h<N>`，`min_y` 为 -N/2，地形都在 -1664 到 384，只有维度高度在变）；`scripts/server-walk.sh` 在专用服务器上跑同一个 walk（环 6/8/14，walk 60 秒，空闲 120 秒，释放 120 秒），`ServerAutoCommand` 让服务器自己执行命令并在结束后停服，每 60 秒一次完整 GC 的类直方图，12 分钟硬性超时；`scripts/height-curve-summary.py` 汇总。不带客户端是因为客户端区块仍是整列数组（A5），会遮住服务端曲线。
- 结果（最终代码，一档一档串行）：

| 高度 | 区段数 | walk tick | 空闲 tick | 存活堆 | LevelChunk | ProtoChunk | 数组字节 |
|---|---|---|---|---|---|---|---|
| 4096 | 256 | 5.8 ms | 3.7 ms | 288 MB | 49 | 792 | 27,760 |
| 65536 | 4,096 | 6.0 ms | 3.7 ms | 288 MB | 49 | 792 | 27,760 |
| 262144 | 16,384 | 5.9 ms | 3.4 ms | 291 MB | 49 | 792 | 27,760 |
| 1048576 | 65,536 | 6.6 ms | 3.3 ms | 291 MB | 49 | 792 | 27,760 |
| 2000000 | 125,000 | 7.3 ms | 3.0 ms | 292 MB | 49 | 792 | 27,760 |

  高度跨 490 倍：堆、区块数、数组字节不变；空闲 tick 3.7 到 3.0；walk 中 tick 5.8 到 7.3（高度 200 万档比 4096 高 1.5 ms，趋势很小，下一步用同档重复运行确认是不是噪声）。
- 曲线上发现并修掉的随高度增长的项（按发现顺序）：
  1. 原版的 BIOMES 步骤对每个区块的每个区段采样生物群系并分配区段（`init_biomes` 线程把 CPU 占满，105 万高度时一个区块的升级就在做 O(n²) 的区段表复制）。`SectionWorldgenEntry.ownsBiomes` 把 `NoiseBasedChunkGenerator` 自己的 `createBiomes` 当成「被别人重写」，所以对所有噪声生成器都没生效；判定改为只在子类再次重写时保留原版步骤。
  2. 原版自然刷怪每个区块每个 tick 在 `[世界最低点, 地表]` 随机选 Y，世界越高越几乎全落在没加载的区段，每次都要去生物群系源做多噪声采样。`NaturalSpawnerLoadedMixin` 把落在没加载区段里的尝试直接放弃（那里读到空气，刷不出怪）。
  3. 保存没到 FULL 就卸载的 ProtoChunk 时，原版序列化器对维度里每个区段编码方块和生物群系容器（审计里的 D1、D4，我当时误判为「很少发生」，实际是 walk 中最大的耗时：25 个栈采样里 23 个在这里）。稀疏区块现在只写它持有的区段，光照循环收窄到持有区段上下各一格，没有后处理标记时不写后处理列表。
- 仍未测（垂直一次性跳跃已测，见下）：玩家在垂直方向上移动（walk 只水平移动，地形都在 -1664 到 384）；列在不同高度的两名玩家；保存后重启再加载（walk 的释放阶段会卸载保存，但没有重新加载）；客户端（A5）。
- 全量 GameTest 189 项，只有已知会间歇失败的 `viewStepsAcrossBoundaryWithoutReloadingSections` 失败（本轮 3 次运行里有 3 次失败，次数 1、17、20，关掉重打包的对照里也失败，原因没有查）。

**深度可变的默认世界（2026-12-02）**：
- 创建世界的 World 标签页（种子下面）有深度滑条，7 档：原版（-64）和 -2,048、-8,192、-32,768、-131,072、-524,288、-1,000,000（即高度曲线测过的高度的一半）。选一档后，基于原版主世界设置的世界类型的主世界换成 `maxy:deep_<深度>`（维度类型加噪声设置）；世界类型改变会重置维度，已选深度会被套回去；平坦、巨型生物群系、放大化、调试、自定义的世界类型滑条不可用。深度写在存档的维度类型和噪声设置引用里，不需要额外保存。
- 数据：`scripts/make-deep-data.py` 从 abyss 的数据生成六档的 `dimension_type/deep_*.json` 和 `worldgen/noise_settings/deep_*.json`。abyss 与原版 overworld 设置只差三处（噪声的 `min_y`/`height`，`final_density` 和 `initial_density_without_jaggedness` 里底部斜坡的 `y_clamped_gradient` 锚点，`final_density` 外面的 `maxy:abyss` 包装），深度世界就是原版设置加上：范围 [-深度, 320)、底部斜坡锚在新底部、不带深渊包装。
- 生成：低于原版最低点的部分沿用世界 2 在 -64 以下的流程（`DeepBands`：按 64 格带重复的特征、矿脉、岩浆、雕刻），地面以上不变。`MaxYWorldTypes.isAbyss`（深渊的坑、山环、aquifer 和雕刻规则）与新的 `isDeep`（深层带）拆开，深渊的特殊处理独立；`DeepBands.WORLD_BOTTOM` 不再写死 -1664，取噪声范围的最小值；`DeepBands.pits()` 区分两种上下文。
- 实测（`Deep 8192`、`Deep 1000000`，同一水平位置，`maxy count`）：-64 以下一直是深板岩加洞穴加矿石，到 -999,900 仍有钻石和铁矿，不是空气；每个深度带第一次生成约 230 到 460 毫秒（第一次预热 1861），从 -64 到 -999,900 持平。
- 已知：两个深度的世界在 y=0 到 15 带里同一水平位置的方块数有极小差别（石头 2291 对 2292，深板岩 834 对 832），其余带完全一致，没有查原因，可能是某个生成步骤仍读了世界底部或高度。（2026-12-04：原版矿石有以最低高度为锚点的高度范围，但深世界的特征放置已在原版边界上下文里（`FeatureContexts.run` → `DeepBands.CONTEXT_PLAIN`，锚点按 -64 解析，不随世界高度变），所以这不是 y 0..15 差别的原因；原因仍未查明。）
- 开发探针：`-PmaxyCreateWorldProbe` 让客户端自己打开创建世界界面并拖动滑条，记录每档生成的维度；`scripts/make-deep-world.py`、`CMD`/`SAVE`/`NOSNAP` 环境变量让 `server-walk.sh` 在深度世界上跑命令。

**A5 客户端稀疏区块（2026-12-02，进行中）**：
- 做法：`ColumnSections.sparseFor` 扩到客户端——维度类型在 `maxy` 命名空间下的 `ClientLevel`，区块用服务端同一套 `SectionTable`（按 Y 的稀疏表）。原版服务器和普通世界仍是整列数组（原版包带全部区段）。
- 客户端里原来按整列循环的位置：`ClientPacketListener.enableChunkLight`、`queueLightRemoval`（两个循环，遗忘一个区块时）改成只处理持有的区段（`ClientSparse`，`ClientSkyDataMixin`）；原版区块包（没有 MaxY 区段条目）进稀疏区块时按顺序读出，空气不保留；服务端标为未加载的区段，稀疏区块不持有（读起来是空气），渲染器会重新网格化它；`ReceivedSections` 从按下标的 `BitSet` 改为稀疏整数集合；`FogVisibility`、`SectionDebugRenderer`、`MaxYClientLightCommand` 的区段读取改为只读（不分配）；稀疏区块里缺失区段的生物群系读取不分配。
- Sodium 0.6.13（`SodiumSparseMixin`，`@Pseudo`）：`RenderSectionManager.onChunkAdded`/`onChunkRemoved` 原来对 `minSection..maxSection` 每个 Y 建/删一个渲染区段（深度 -1,000,000 的世界每个区块 62,500 个），改成只为持有的区段建，并记录已建的以便删除；`scheduleRebuild` 让渲染区段跟随持有的区段（晚到的区段补建，已不持有的删掉）；`onSectionAdded`、`LevelSlice.prepare`、`ClonedChunkSectionCache.clone` 里的 `getSections()[下标]` 通过 `SodiumSections` 取区段。Iris 的区段读取走 Sodium 这一路，没有单独的读取。
- 实测（`scripts/client-probe.sh`，开发客户端，`/maxyclientsparse`）：abyss 世界（高度 2048）：559 个区块全部稀疏，持有 8,950 个区段（整列数组长度总和 0），Sodium 渲染区段 8,950。`Deep 1000000`（高度 1,000,320）：709 个区块，持有 9,182，渲染区段 9,182，整列数组 0（整列分配需要约 4,400 万个区段）。传送到 -500,000 后：2,172 个区块，持有 382，渲染区段 382，无异常（第一次实测渲染区段 12,783 远多于持有 491，原因是被服务端卸载的区段没有删渲染区段，已修）。
- 还没测或已知不处理：画面是否与整列版本一致（Sodium 的可见性遍历只经过已存在的渲染区段，原来未加载区段是空占位，遍历会穿过，现在不存在——要看空洞后面的地形是否还被渲染）；稀疏客户端区块不再预先把未加载区段的光照状态标成空；`handleChunksBiomes` 的群系替换本身（`replaceBiomes` 读稀疏客户端区块）没有验证，只是把它的重绘循环限在视距内。
- 原版渲染器（没有 Sodium，2026-12-06）：`ViewAreaWindowMixin`：MaxY 维度里 `ViewArea` 的纵向网格不再是每个 Y 一层（Deep 8192 视距 15：511,252 个渲染区段；Deep 1,000,000 是 6,000 万量级，上一次试跑撑爆内存），而是相机周围 ±视距 的窗口（31³ = 29,791 个），同横向的环绕取模，`repositionCamera`/`setDirty`/`getRenderSectionAt` 按相机区段 Y 定位，窗口外返回空。`RenderChunkSparseMixin`：原版网格化用 `getSections()` 拷贝区块方块，稀疏区块是空数组，所以原版渲染器此前什么都画不出（实测 0/511,252 个可见区段，改后 474/29,791）；改为拷贝持有的区段。`handleChunksBiomes` 的 3×3×整列高度 重绘循环限定在玩家 ±视距 的区段里。实测（Sodium 之外的开发客户端，`/maxyclientsparse`）：Deep 8192：视图区段 29,791，可见 474；Deep 1,000,000：视图区段 29,791，可见 436，客户端加集成服务器的工作集 5.5 GB（含服务端生成，没有拆开量），退出世界约 19 秒（保存后进程结束）。没有对比画面是否正确（只数了区段），也没有测纵向移动时窗口跟随。
- 客户端退出世界时集成服务器的卸载循环：这次 Deep 1,000,000 的退出在 19 秒内完成，上一条里“40 秒后仍未退出”没有再出现，原因没有查（可能是 A3 高度图修复，也可能是当时探针的负载）。

### A2 列 facade 窗口化（核心工作量）

现在 `LevelChunk.sections` 长度 = `getSectionsCount()`。无限高时必须改为**每列一个动态窗口**：

- 每个 `ChunkAccess` 自己就是 `LevelHeightAccessor`；让 MaxY 管理的列报告 `[windowMin, windowMax)` = 该列已加载区段的包围范围（+ 余量），`sections` 数组按窗口重分配。原版“从 min 到 max 循环”的代码自动变成 O(窗口)。
- 维度级 `Level.getMinBuildHeight/getMaxBuildHeight` 返回打包极限（逻辑范围），`DimensionType` 的 4064 校验绕开；**任何按维度高度分配数组的代码都必须在 A2 之前被找出并改掉**。
- 已知要改的原版分配点：`LevelChunk`/`ProtoChunk` sections、`ChunkHolder.changedBlocksPerSection`、`Heightmap`（位宽由高度决定，且 `update` 向下扫描到 minBuildHeight）、`ChunkSkyLightSources`、`ClientboundLevelChunkPacketData` 的整列缓冲、biome 包、客户端 `ClientChunkCache`、原版 `ViewArea`、`LevelChunk` 构造器、结构 `getBaseHeight`、`NoiseChunk` 的 cell 数、`BlockPos.betweenClosed` 全高循环（爆炸、信标、生成搜索等）。
- 风险点：同一列里两个玩家 Y 相距很远时窗口会被撑大。1.0 处理：窗口跨度上限（按两倍垂直视距），超出时该列视为两个窗口中的一个“主窗口”，另一侧的访问走 `SectionAccess` 稀疏路径（原版代码看到空气）。这个需要先做一个 spike 验证 mod 不会因 `getSectionIndex` 越界崩溃。
- design 4.6 静态契约扫描扩展到 facade：新增禁止模式“`getSectionsCount()`/`getMinBuildHeight()` 用于数组长度”。
- 验收：在 `height=2048` 世界上开启窗口模式，全部 GameTest（当前 161）、compat probe（tb/litho/ru/yung）0 mismatch，内存随已加载区段数增长而非随高度增长。

### A3 Heightmap / 天空光

- Heightmap 值域改为 32 位（不再 `ceillog2(height)`），`update` 向下搜索只走已加载区段，到底仍未找到时回落到 `ColumnMetadata` 的生成期值（未加载 = 生成期状态）。这同时收尾现有 open item“hole heightmap”。
- 天空光：`SectionSkyLightSources` 已是 per-column sourceY 模型、`defaultSkyLight` 按 Y 给默认值，基本可直接用；需要确认 `darkTop` 和客户端 `ClientSkyDataMixin` 在窗口模式下不读窗口外。

### A4 生成：无限向下 / 向上

- `ColumnNoiseWindow`（每列 ≤2048 窗口）保持：它锚定在地表附近，决定 heightmap/profile；窗口外区段已经是“自己评估真实噪声”或“窗口顶以上为空气”。需要新增的是**周期性深层**：窗口底以下按 D1 规则生成，任何 Y 的单区段成本 O(1)，不能依赖从窗口底向下累积的状态。
- 新世界类型 `maxy:infinite`（可选沿用 W1/W2 的预设机制）：原版地表 + 无限深层 + 无限天空。
- 结构：`getBaseHeight` 已在 2048 窗口内；深层结构（要塞/矿井）按深层带复用 `TierContext`/`HeightBand` 的“带内原生坐标”做法。
- 持久化：`MaxYRegionFiles` 一个区段 Y 一个目录，无限 Y 下目录数无界但只建被访问过的层；建议改为 3D 区域（32×32×32 区段一个文件），减少极深/极高处的零散文件。可放 1.0 后期或 1.0.x。
- 验收：y=±1,000,000 处生成、放置/破坏方块、重启后存档一致；同 seed 不同加载顺序结果一致（design 12）。

### A5 客户端窗口化

- 客户端列窗口 = 相机 Y ± 垂直视距（客户端只有一个视点，比服务端简单）。`ReceivedSections`、`FrontierFog`、`GapFog` 改为窗口内相对索引或直接用区段 Y。
- Sodium 0.6.13：`RenderSectionManager` 本身按区段 long 稀疏存储；需要 `@Pseudo` mixin 处理遍历的世界上下界、`LevelSlice` 拷贝时的 `getSections()` 索引（memory：Sodium 走自己的 LevelSlice，原版钩子不覆盖）。Iris 阴影 pass 同样受世界上下界限制。
- 浮点：±1M 下 float 相机相对渲染精度够用（与原版 X/Z 1M 处同级），不需要特殊处理，验收时目视检查。
- 竖直行走实测（2026-12-03，dedicated server，视距 6，40 b/s 向下走 60 s，同一构建）：Deep 8192 中位 tick 13.0 ms，Deep 1,000,000 为 13.3 ms，持平。过程：先是 1M 31.4 ms 对 8192 12.0 ms；按 tick 阶段计时发现差距全部在 flush 阶段（1M 约 9 ms，8192 约 1 ms），其中光照包构造是原版对每个光照区段的循环；光照区段的有效位在 1M 高度列中间，仅限制循环上界不够，改为让循环变空、按掩码的置位直接访问（见高度无关审计 D3）后 network 3.5→0.4 ms、lightChanges 5→0.35 ms。tick 阶段计时的 flush 拆成 lightLifecycle/pendingSky/lifecycles/network/lightChanges，仍在 `-Dmaxy.benchmark.instrument=true` 下输出
- `viewStepsAcrossBoundaryWithoutReloadingSections` 的不稳定根因：GameTest 在服务端线程同步 tick runtime，而生成跑在 worker 线程的真实时间里，按逻辑 tick 等不到生成完成；真实的重载总会伴随去物质化，所以断言改为只检查去物质化计数为 0。GameTest 现为 190/190
- 垂直移动后远处窗口的加载延迟（2026-12-06，`MAXY_JUMP_DY=-3000,3000 maxy viewrings 0 0 6 8 14`，Deep 8192，环 6/8/14，专用服务器）：`MaxYViewTest` 新增跳跃阶段（settle 后把玩家一次性垂直移动若干格，记录内/外/远环各自重新完整所需时间）。改前：表面首次加载到完整约 30 秒（5649 个区段，约 185 个/秒）；跳到 -2800 内环 5.5 秒、外/远环 11.5 秒；跳回 200 约 3 秒（区段还在）。这 30 秒不是 CPU 瓶颈：对服务端 JVM 每秒 jstack，生成工作线程（23 个）大半时间空着，服务端线程前 10 秒左右一直在 `mayHaveStructureStarts`（每个列请求对每个结构集的 17×17 个区块各做一次带随机数播种的 `isStructureChunk`，几千次/列，在服务端线程上）。改为随机散布放置按 spacing 大小的区域各问一次潜在区块（`VanillaSectionStructureIndex.mayHaveStarts`，其余放置类型仍逐块），结果等价（`StructureStartProbeGameTests` 对 1692 个列与逐块版本比较，含有/无起点两种答案）。改后：首次加载 14 秒；跳到 -2800 内环 3.5 秒、完整 9.0 秒；跳回 2.5 秒。剩下的是生成阶段之间的依赖等待（采样里工作线程约一半时间有活）和 `light` 线程（单线程）与生成交替，没有再改。“竖直移动后远环 30–40 秒”这个数字最初来自 2026-12-05 我自己的一次客户端运行（用户存档副本，环 3/3/24，飞高 4 个区段，远环持有 6191 → 18246，约 200 个/秒），不是用户的报告，当时的壳厚度/配置也已回滚。按当前默认配置在同一存档副本上复测（`maxy viewrings 782 469 3 3 24`，MAXY_JUMP_DY=64,-64）：各 0.5–1 秒完整，没有复现。所以这条旧数字不能当作现存问题；上面的结构探针优化只是首次加载/大跨度跳跃的真实改进，不是它的修复。

- 两个玩家在不同高度（2026-12-03，固定玩家在地表 + 走动玩家向下飞 2400 格，同一构建）：阶段计时 1M 与 8192 持平（generation 约 5～6 ms、lifecycles 0.3～2.8 ms、network/lightChanges 均 <0.5 ms）；整体中位 tick 的单次差距（23.0 对 17.8）在运行间噪声内（同条件单人两次差 1.3 ms），没有阶段支持它。LC/PC 两边相同
- 保存→重启→重载（`maxy farpersist setup|check`，`REUSE=1` 在同一世界目录上重启）：Deep 1,000,000 的 y=−999000 / 5 / 256 附近各写两个相隔一个区段的标记方块，一次保存时区段仍在内存里，一次先撤视图等区段卸载（约 6 s）再保存，两种路径重启后全部读回。测试写法的坑：只有一个视图逐个移动再等加载读不到（10 s 超时），同时给每个区段各开半径 0 的视图就能读到；这个差异未深究（真实行走里区段随视图移动加载正常）
- 深层矿石密度（2026-12-04，Deep 8192）：原版深度（y ≥ −64）按原版；以下每一层的密度取原版在 y=−64 处的密度（`DeepBands.bottomDensity` 从高度提供者实测，每个高度范围一次），与世界深度无关，原版段内随深度变化的形状不再按 64 格重复。每个 256×256 范围、64 格带内的深板岩矿石数：钻石 原版段 5802，−192 带 9372、−1024 带 9158、−4000 带 9486；红石 8344 / 24851 / 25215 / 25828；金 5078 / 3123 / 3102 / 3040。在 −64 处原版密度为 0 的放置（铁中层、铜、青金石、绿宝石、煤下层、晶洞、深层地牢）在原版深度以下没有。矿脉（铜铁矿脉的噪声填充）见下一条。全部 GameTest 190/190（第一次一项天光测试 `enclosedCaveKeepsSkyZeroAcrossRoofSectionReload` 失败，同代码第二次通过，疑为时序不稳，未查）
- 生成顺序一致性（2026-12-04，`/maxy gendigest <x> <z> <半径> <最低区段> <最高区段> <up|down|shuffle> [seed]`，Deep 8192，同一个世界的全新拷贝各跑一次）：5×5 列的盒子，地表带（区段 −2..10）与深层带（区段 −14..−4）各逐个区段按自下而上、自上而下、随机顺序生成，对四周一个区块、一个区段都在盒内的 180 个内部区段算方块哈希，三种顺序逐个相同（127 个不同哈希值，不是空内容的比较）。边缘一圈不比较：盒外邻居的特征写入是否落进来取决于盒外是否被生成
- 极端 Y 的物理（2026-12-04，`maxy extremey`，Deep 1,000,000，无玩家，区块票据 + 每区段一个半径 0 的视图）：同一个盆地（石头地板、隔墙，水源在地板上方 6 格、三格红石线接红石灯、红石块推动朝上的活塞、悬空的沙子、一个物品、一头猪）在 y=−999008、0、256 三处各建一份，跑 160 个服务器 tick 后检查：水落到地板并铺开（55 格）、灯亮、活塞伸出带头、沙子落地且原位为空气、物品和猪静止在地板上，三处全部通过。流体、方块事件、掉落方块、实体物理在极端 Y 与地表一致。没有覆盖：熔岩、跨区段边界的流体、实体跨区段移动、玩家在场、重启后继续（红石/流体计划刻存盘）。测试写法的坑：物品生成带随机初速，会被抛到墙上，要清零速度才可比较。
- 极端坐标的物理，补全与重启后继续（2026-12-05，`maxy extremey [chunkX chunkZ [all|setup[N]|resume]]`）：盆地加了熔岩（独立的一格宽围栏里，落一格后铺开 10 格）、水源改到地板上方 20 格（落过 base+16 的区段边界）、沙子和物品也从 base+20 落下（实体跨区段）；同样的三个高度在 (0,0)、X=+1,000,000/Z=−1,000,000、X=−1,000,000/Z=+1,000,000 三处全部通过（260 tick）。重启后继续：`setup200` 建好并跑 200 tick 后停服，`resume` 重启后在同一世界上再跑 260 tick 检查。这一项第一次跑就暴露了存盘丢失：同样的命令八次里五次，重启后一个或两个区段的方块全丢，回到刚生成的样子（水源、围墙、沙子都没了）。逐步查：每次读回的存档在同一份世界上重放结果相同（丢在存盘，不在读盘）；停服前这些区段的数据（`SectionData`）既没有 `access` 也没有 `section`，生成生命周期卡在 LIGHT（`holder=light`，光照引擎在忙，LIGHT 阶段要等它空闲），而区块里的活区段早在 FEATURES 就已装入并在 tick。数据没有区段，写出的记录就没有方块，保存还把它标成已存（`persisted`、清了脏标记）。成因是存盘只从 `access`（FULL 之后才有）或 `data.section`（去物质化时抓取）取方块，没有第三个来源。修法：`saveSectionsForChunkDetailed` 写一个既没有 access 也没有 section 的数据时，只在写的这一刻让区块里的活区段顶替（序列化在调用线程里复制），写完恢复成空，不改数据本身，生命周期照常往前走。第一版的修法是直接 `captureSectionState`（抓取方块、计划刻、方块光），结果水和熔岩在重启后丢了：抓取把早期的计划刻快照放进数据，之后又被还原；只顶替方块、不碰数据就没有这个问题。修后同一个测试八次里方块全部保存，只剩猪的 `onGround` 在检查那一刻碰巧为假（跳起来）导致的三次误报，测试里去掉了这个条件，之后再跑四次全部通过。新增 GameTest `saveWritesTheLiveSectionOfDataThatHoldsNone`（195/195）。没有处理：卡在 LIGHT 的区段里的方块实体和计划刻不随这条路径存（计划刻在区块自己的存档里；方块实体未验证），这些区段在光照引擎空闲后自己会到 FULL；光照引擎在 200 tick 后仍报告有未完成的工作（熔岩、红石灯持续发光）也未深究，只在这个人为的“生成完就大量改动”的测试里出现。
- 顶端 y=+1,000,000（2026-12-07，`Abyss H2000000`，高度 ±1,000,000，`maxy extremey` 基点 −999008、0、999936）：同一个盆地（水、熔岩、红石灯、活塞、沙子、物品、猪）在 (0,0)、X=+1,000,000/Z=−1,000,000 三个高度的 260 tick 检查全部通过；X=−1,000,000/Z=+1,000,000 角 `setup200` 后重启 `resume` 也全部通过（三个高度的区段都从存档读回）。至此验收清单第一项的 +1M、0、−1M 三个高度、三个角都有结果；没有覆盖玩家在场。
- 三圈统计（2026-12-07，`maxy viewrings 0 0 6 8 14`，Deep 8192，视距 14，一个玩家，25.7 s 稳定）：内圈 2197/2197（100% 已加载），外圈 2394/2394，远圈 1056/1056；持有者合计 5647 = 2197 + 2394 + 1056，`shared=0`、`mismatches=0`（没有区段同时被两个环持有，环按 `ViewRings.ringOf` 的距离分段，持有者按所在环建）；玩家离开后持有者归 0。没有逐环的“只生成了可视区段”的计数：外圈 2394 个持有者对 8192 高度的全体积是远小的子集，但没有与按可见性计算的集合逐个比较。
- 光照 GameTest 偶发失败（2026-12-07，未复现）：当前代码连续三次全量 198/198（空载一次，24 个满载的 python 进程一次，72 个一次），所以没有原因可写；之前 3/4 失败的那几次是同时有客户端和服务端在跑。没有改测试，也没有加等待。
- SparseVisibility 的开销与一次重写（2026-12-07，开发客户端 Sodium 0.6.13，Deep 8192 的 deep8k 存档，视距 10、外圈 14、远圈 24，2601 列、2.65 万个持有区段，关垂直同步）：第一版延续步骤对持有的区段是“有几何就放行”的普通广度优先，没有用区段的连通数据、进入方向、视角掩码和“远离相机”的限制，所以走到了 Sodium 本不会走的区段（相机背后与山体里的）：每次图更新多访问 112 到 330 个持有区段，其中 99% 带几何。这是实现偏离了 Sodium 的规则，与“未持有的区段按表面高度二分”这个设计无关。（前一版记录里“没有延续远圈整个不画”和“多出 330 到 490 个是必要的”都不对：关掉延续时 Sodium 自己在地面就有 1145 个可见区段，之前记的 906 是另一时刻的值，Sodium 的可见数随区段建好会变。）现在的延续步骤（`SparseVisibility.continueWalk`）沿用 `OcclusionCuller.processQueue` 的规则：从 Sodium 已到边缘的区段出发，按 `visibilityData` 和进入方向（`VisibilityEncoding.getConnections`）、视角掩码、远离相机的方向走，按层推进；唯一的差别是没有渲染区段的邻居：表面以下实心不放行，表面以上是全连通的空气，用不带区段对象的虚拟格子，进入方向记在自己的表里。结果：地面（y=143）关掉延续 1145 个可见区段，开着 1147；每次图更新新增 2 个持有区段，走 4048 个虚拟格、约 6500 个格子，1.4 到 1.6 ms（按帧平均 0.5 到 0.6 ms，只在图更新时发生）；悬停在 y=260：387 对 389，新增 1 到 2 个。另一个对照：把连通数据与角度都关掉（所有面都通，仍然只往远离相机的方向走）结果与开着完全相同（2 个新增，4048 个虚拟格），所以此处限制新增的是“只往远离相机的方向走”与 Sodium 自己已经到过这些区段，不是连通数据。在这两个位置延续步骤几乎没有可见的作用：远圈的持有区段与外圈在同一高度带连成片，Sodium 自己的遍历就走得到；它的作用场景（外圈边缘以外相邻列的高度带不重叠，例如山脊与山谷）没有构造出来测。没有 GPU 计时；fps 是瞬时值，开着与关着在噪声内。开发开关 `-Dmaxy.noSparseWalk=true` 与客户端命令 `maxyclientsparse` 的输出项（`sodiumVisible`、`fps`、`walkFrames`、`cells/frame`、`visited/frame`、`withGeometry/frame`、`virtual/frame`、`ms/frame`）保留；自动命令的步骤分隔符除了 `|` 也接受 `;`（Windows 的批处理会把 `|` 当管道）。
- compat probe 带 mod 的四个集重跑（2026-12-07，修了群系平局与顶端高度之后，`maxy compat 0 0 4 8`、`100 100 4 8`、`300 300 4 8` 各一次，每次 16 列 384 个区段）：litho（Terralith、Lithostitched、Tectonic）、tb（Biomes O' Plenty、TerraBlender）、ru（Regions Unexplored、Biolith、Lithostitched）、yung（Yung's 四件）四个集全部 12 次都是 0 个方块、0 个群系不一致；群系里 Terralith、Biomes O' Plenty、Regions Unexplored 的 quart 都在比较范围内（每次 1.8k 到 17k 个）。到此验收清单「compat probe 0 mismatch」在这四个集上成立。
- Lithium 客户端（2026-12-07，开发客户端无 Sodium，Lithium 在 mods，`showLoadWarnings=false` 以便自动命令越过启动警告，deep8k 存档，内置服务端）：Lithium 读到 5 个覆盖，`maxyclientsparse` PASS（1089 个区块全稀疏、持有 12752 个区段），日志没有 ERROR。启动警告界面本身没有在自动运行里验证（用户在手动运行里看过）。
- Sodium 0.6.13 + Iris 1.8.12 客户端实测（2026-12-07，ComplementaryReimagined r5.7.1，`Abyss H2000000`，观察者模式，`run/iris-test.sh`、`iris-corner.sh`、`iris-refill.sh`）：
  - 第一轮发现卡死：连续下降时单帧最长约 81 秒。原因是原版 `ClientPacketListener.readSectionList` 对每个光照包扫一遍维度的全部光照区段（200 万高是 125,000 个，天空光、方块光各一遍）。`ClientSkyDataMixin` 改为只访问两个掩码点名的区段，顺序不变；同样的 60 次 64 格传送从将近 5 分钟变成 7 秒。8192 高的世界看不出这个开销，所以之前的实测没碰到。
  - 地表、y=999,936 与 −999,008 的盆地（水、熔岩、红石灯、活塞）、X=+1M/Z=−1M 角落的盆地和地表，截图正常；原点与角落两处 `maxy extremey` 在玩家在场时 PASS。没有崩溃和 `SectionContractViolation`。
  - 角落与全新的 (500,000, −500,000) 对照：都在约 60 秒内加满 2601 个区块。角落画面里的条纹面是世界边界。
  - 垂直移动 3840 格（每 2 tick 一次 64 格，或一次跳到）：离开地表后原区段全部卸掉；回到地表约 2 秒出现地形，约 9 秒可见区段满（1815），约 17 秒持有数稳定。下到深处约 3 到 8 秒玩家周围 27 个区段到齐（abyss 深处是空气，画面本来就是空的）。
  - 没有覆盖：其他光影包；X−/Z+ 角落的客户端画面；飞行或坠落（用的是传送）；深处有实心地形的 Deep 世界；雾的行为没有专门检查。
- 每环生成集合与圈层顺序（2026-12-08，`maxy ringorder <x> <y> <z> <盒半径> <偏移区块/内/外/远,…>`，`run/ringorder.sh`，Deep 8192 的两份全新拷贝，一个假玩家，`tick freeze` 以排除生成之后的流体与随机刻）：
  - 每环（视图首次稳定后，统计附近完成生成的区段）：圈 6/8/14 时内圈 2197 全部加载；外圈生成 1960 = 持有 1960 = 可视 1960（该环共 2716 个位置）；远圈生成 594 = 持有 594，区段 Y 只有 2 到 4（地表）；环外生成 0，三环持有者互不重叠。圈 2/3/16 时同样（外 173，远 1056，Y 3 到 4，环外 0）。「完成生成」指走完 FEATURES；作为邻居只做到 CARVERS 的区段不计。
  - 顺序：同一个 9×9×9 区段盒（729 个区段，185.6 万个非空气方块），一份直接进内圈，一份先让它处于远圈（完成 81 个）、再处于外圈（688 个）、最后进内圈（729 个），逐区段方块哈希 729 个全部相同。这补上了验收清单第三、四项；它是服务端命令而不是 GameTest（GameTest 没有玩家，测试世界是平坦生成器），只测了一个地点、一个种子。
- 光照 GameTest 偶发失败的原因与修复（2026-12-08）：`lateralSourceSectionUnloadStopsLightingActiveNeighbor` 在约 8 轮里失败 2 次，现场是卸载后的区段 `LIGHT_AND_DATA`、光照层全零、光照线程没有待办。MaxY 的区段启用/停用走自己的队列，在每次 `runUpdate` 开头执行；区段状态（装载与 `setBlockState`）走原版队列。原版队列积压时，早先提交的“有方块”状态在停用之后才执行，卸载掉的区段就一直留着一个空光照层（只占内存，亮度是 0）。修法：`VanillaSectionLightAdapter.onSectionUnloaded` 停用之后在原版队列里再提交一条“空”状态，排在它们后面。新增 GameTest `queuedStatusDoesNotOutliveSectionUnload`（修前失败且现场相同，修后通过），之后连续 6 轮 199/199，单元测试 221 项通过。此前记录过的另一个同类偶发用例（`sourceSectionUnloadStopsLightingActiveNeighbor`）走同一条路径，没有单独复现。
- 深处水平行走与 y=0 的内存和 tick 对比（2026-12-05，Deep 1,000,000，同一起点 (760000, 200000)，视图 14、圈 6/8/14，40 格/秒走 60 秒，`MAXY_WALK_Y` 指定起始高度）：第一次 y=−999900 比 y=0 慢约 15 倍（走 60 秒用了 14 分钟没走完，`finishedInView` 一直为 0，服务端线程卡在 `getChunk` 等区块）。全线程栈里只有光照线程在跑：`SkyLightColumnMixin` 的 `removeWholeColumn` 在每个 (x,z) 上从列的最低光源（地表附近）每个区段走到全局最低有光数据的区段（`hasLightDataAtOrBelow` 是全局的），中间 6 万多个区段都是空的，每个一次哈希查找，一个区块 256 列。这是又一处 O(高度)。修法：新增 `maxy$candidateSections`，只走本区块与四邻区块持有的区段及其上下各一格（引擎只给有数据的区段的邻居存数据），`addWholeColumn` 同样；有稠密区块时退回原来的逐个走。修后同一个走：第二秒起 `finishedInView` 正常，整段与 y=0 同样用时（每 20 tick 的墙钟中位数都是 1 秒，90 分位 2 对 3 秒）；稳定后的存活堆（GC.class_histogram 触发整堆回收）y=0：496/573/442/416 MB（60/120/180/240 秒），y=−999900：424/474/373/368 MB，同量级，深处略低。GameTest 195/195。没有量：两名玩家一个在地表一个在深处时的光照线程负载（候选区段集合仍是各自区块的，不是全局的，理论上不受影响，未跑）；候选集合假设光照数据只存在于已加载区段及其上下邻居，原来的逐个走是更保守的，两者在存档世界里没有对拍。
- 圈层滞回（2026-12-04，`maxy hysteresis <内> <外> <远>`，Deep 8192，假玩家站在区段边界，圈 4/6/10，`MAXY_HYST_QUICK=1` 只测稳定点）：静止时稳定后每 300 tick 安装与释放都是 0。玩家在边界两侧抖动时，抖动稳定后的后半段仍在反复安装和释放：1 格宽度每 10 tick 穿一次边界，每 300 tick 安装约 6400、释放约 3500（平均每次穿边界约 208 次安装）；跳 1 个区段（每 40 tick）安装约 1600、释放约 900；跳 2 个区段安装约 3700、释放约 2100。只有内圈（4/4/4）时同样的 1 格抖动每次约 81 次安装和释放（一个 9×9 的面），所以内圈盒没有滞回，外圈与远圈加在上面的是其余部分；远圈的 1 个区段滞回和外圈 200 tick 宽限并没有挡住这种抖动。代价：平均服务器 tick 4.3 ms（静止）→ 5.6 ms（1 格抖动，每秒穿两次边界），内圈 4 的规模；每次穿边界的工作量随内圈半径的平方增长。没有改代码。
- 远圈 holder 的内存（同一测试，稳定后 GC 两次的堆）：4/4/4 约 286 MB（81 列），4/6/10 约 397 MB（441 列），4/6/14 约 491 MB（841 列），每个远圈列约 0.25 到 0.3 MB。4/6/14 与 4/4/4 的类直方图差 205 MB，大头是生成缓存而不是区段：`ColumnFeaturePlan$Candidate` 24.5 MB（每列约 670 个）、`CarverReplay$Ellipsoid` 18.8 MB、`BlockPos` 12.7 MB、`HashMap$Node` 11.8 MB，加上 `long[]` 28 MB。这些在列的生成上下文（`generationColumns`，列释放时才清）和 `CarverReplay` 的 8192 列 LRU 里，列在远圈里被持有就一直留着。所以“发送后释放区段”本身省不了多少，要省的是远圈列生成完之后的计划和碳化缓存。外推：远圈 32 约 4225 列，约 1 GB 级，与原版同视距的区块内存同量级，没有量过原版。没有改代码。
- 生成缓存重建成本（2026-12-04，4/6/14，Deep 8192，新世界，1490 列，`maxy gen timing`）：列元数据每列墙钟 33.9 ms、CPU 23.3 ms（已持久化）；地物计划 `FEATURE_PLAN` 48554 次、每次 CPU 0.021 ms，折合每列约 0.7 ms CPU（墙钟约 1.4 ms）；`CARVERS` 阶段 6839 个区段、每个 CPU 0.274 ms，折合每列约 1.3 ms CPU（含碳化追踪，墙钟约 1.9 ms）。丢掉计划和碳化缓存后重建，每列约 2 ms CPU，是列元数据的约 1/10，所以丢弃重算比存盘合算；列元数据是贵的那部分，已经持久化，丢缓存时不动它。
- 远圈内存归因（2026-12-04，4/6/14，Deep 8192，稳定后释放实验：`dropGenerationColumnsForMeasure` 与 `CarverReplay.clearForMeasure`）：稳定点堆 489 MB；丢掉全部 970 个列生成上下文（`generationColumns`，里面是地物计划、`SurfaceColumnCache`、列共享的 SURFACE `NoiseChunk`，后者是 `DensityFunctions` 节点和样条那一批对象的来源）后降到 362 MB，每个上下文约 131 KB；再清碳化回放降到 337 MB（约 25 MB）。合计释放 152 MB，占 4/6/14 比 4/4/4 多出的约 205 MB 的约 74%，剩下约 51 MB（每列约 67 KB）是区段、区块、延迟写等，没有再拆。修正：上一条按类直方图把大头归到地物计划和碳化只有约四分之一，实测大头是整个列生成上下文，主要不是 `Candidate`。上下文只在列卸载或元数据变化时才移除，有 `generationColumnPins` 记录正在生成的列。要省的话规则是“没有 pin 且空闲一段时间的上下文丢弃”，重建成本在上一条（计划约 0.7 ms、碳化约 1.3 ms 每列）之外，共享 `NoiseChunk` 的重建成本没有单独量。没有改产品逻辑；为实验在 `SectionRuntime` 与 `CarverReplay` 各加了一个开发用的清缓存方法。
- 列生成上下文的回收（2026-12-04）：生命周期跟需求走，不用定时。一个列的上下文（共享 SURFACE `NoiseChunk`、地物计划、表面与群系缓存，约 130 KB）在有生成任务持有它（`generationColumnPins`）或任何视图的工作集覆盖它的列时保留，两者都不成立的当场丢，并清这一列的碳化回放。工作集是 `contextWorkingSet`（`FarShell` 的第二个实例，每个视图一个方块，半径取内圈盒与外圈的较大者，视图离中心超过 1 个区块才移动）；事件只有三个：列离开工作集、pin 释放到 0、视图移除。理由：列永远还有区段可生成，“生成完了”和“空闲多久”都不是需求；远圈列进入远圈时要一次地表区段，建一次、用完即丢，不比不丢时多建；内圈和外圈的列在竖直飞行时每秒要新区段，留在工作集里。实测（Deep 8192，4/6/14）：稳定后堆 376 MB（不回收 491，定时回收 339，差的 37 MB 是 289 列工作集）；上下文对象建 1628 个、丢 1403 个（1138 列，约 1.43 次/列；这个数含空壳：`ensureFreshColumnMetadata` 每次检查都会为被丢掉的列重建一个空上下文，不是真正的重建）。真正贵的重建看共享 SURFACE `NoiseChunk` 的创建次数：不回收 973 次，工作集回收 1157 次（+19%，+184 次，约 0.28 s CPU），只在首次生成时；边界抖动每 600 tick 重建约 90 到 100 次。竖直向下飞 2400 格（Deep 1,000,000，`viewwalk` 40 格/秒，环 6/8/14）：总共建 298 个，飞行期间只丢 9 个，没有重建，玩家离开后全部释放。共享 SURFACE `NoiseChunk` 的创建实测每列 CPU 1.85 ms，重建一个上下文约 4 ms。正确性：`maxy gendigest` 的 `<顺序>+drop`（每读一个区段就丢全部上下文和碳化记录）自下而上、自下而上加丢弃、随机加丢弃的 180 个内部区段哈希逐个相同（99 个区段的地表带 127627a2683fd96e，81 个区段的深层带 2e95c93f82756fe1），生成耗时没变（12.8 对 12.9 s）；GameTest 190/190。没有做：批间不重建（需要按列的待生成计数，现在 `NoiseChunk` 多建约 19%，原因见下一条），工作集半径缩到内圈（外圈列在竖直飞行时的重建没有量）。
- 待排查（列生成上下文的批间重建，2026-12-04，暂不处理）：工作集回收下共享 SURFACE `NoiseChunk` 多建约 19%（1157 对 973，约 0.28 s CPU，只在首次生成时）。成因来自代码阅读，没有量：远圈每列不是一个区段（4/6/14 里每列约 3.2 个持有区段、约 4.6 个经过 SURFACE），同一列的区段同时成为需求，但 `admit(order, capacity)` 按准入顺序和在途上限分批送进调度器；`SectionGenerationScheduler` 在任务创建（第 782 行）加列 pin、结束（第 1333 行）释放，第一个区段结束而第二个还没被准入的间隙里，这一列既无 pin 又不在工作集里，上下文被丢，下一个区段来时重建。修法：按列统计待生成需求（进入 `viewGenerationWishes`、`pendingGeneratedAccess` 时加，准入取消或完成时减），丢弃条件改成“无 pin 且无待生成需求”；`ensureFreshColumnMetadata` 用 `getGenerationColumn(...) != null` 检查存在性会顺带创建空壳，应改成不创建的检查，否则 `contextBuilds` 数的是空壳。排查时先量同一列相邻区段任务的时间间隔。
- 随深度线性增长的结构（2026-12-05，查询，未改）：`MAXY_WALK_SIZES=1` 让 walk 日志每秒报一次从 `SectionRuntime` 经 com.maxy 对象可达的所有集合和映射的大小（反射，开发用）。Deep 1,000,000 竖直下潜 4800 格（视图列约 138 个一直在加载）：`deferredWriteBus.completedSections`、`generatedFeatureSections`（外加 `generatedFeatureSectionsByChunk` 同样的内容）、`writeProvenance` 三者条目数相同，703 → 11641 → 26249 → 39084 → 41388，约每格 8.6 个（138 列 × 每 16 格 1 个区段），都不随区段淘汰释放，只在列卸载时清（`completedSections` 连列卸载都不清，还随存档写成一个 long 数组）。其余的集合（视图、持有者、票据、`store.sections`、`generatedSections` 的 8192 上限窗口）都是平的。按 8.6 个/格外推到 1M：每个集合约 860 万条。字节：`LongOpenHashSet` 一条约 16 字节，所以 `completedSections` 约 140 MB、`generatedFeatureSections` 两份约 280 MB；大头是 `WriteProvenance`，每个区段一个对象，含一个 `BitSet(4096)`（`long[64]`，约 528 字节，创建时就分配满）和一个 `Short2ByteOpenHashMap`，每条约 0.67 KB（2400 格时 18175 条，直方图 `long[]` 在 30 到 60 秒增了 7.6 MB 与之吻合），外推到 1M 约 5.8 GB。用途：`writeProvenance` 在晚到的写入落进已生成区段时判优先级（`applyPendingLateWrites`），已经在列卸载时丢弃，所以按“区段离开所有视图并被淘汰时一并丢弃”与现有语义一致；`generatedFeatureSections*` 只用于列加载时给列的区段索引补种（和测试），淘汰时同样可以去掉；`completedSections` 不能丢（丢了会把写入错路由到永不被取走的待写），要从存储的区段状态推出，或按列用位集存。
- 淘汰时释放生成记录（2026-12-05，上一条的前两项已做）：区段从 `SectionStore` 淘汰时（`tryEvictStoredSection`）一并丢它的 `writeProvenance`、`generatedFeatureSections`、`generatedFeatureSectionsByChunk`，并从 `generatedKeysByColumn` 里去掉它的键（`ColumnKeyIndex.remove`，仅当 `generatedBlockEntities` 与 `pendingWorldWrites` 都没有它；这个索引本来也是只增不减的）。语义与列卸载时一致：之后才到的晚写入在没有来源仲裁的情况下应用。实测（Deep 1,000,000，竖直 4800 格）：三个集合 26499/41177 → 2584/2680（`completedSections` 仍涨到 41177，没动）；`WriteProvenance` 对象 36k → 2.2k；下潜 80 秒与 120 秒的稳定堆 382、362 MB（60 秒下潜之前是 394 到 401 MB），不再随时间爬。正确性：`gendigest` 深层带 `cc5e08ddf0277963` 与地表带 `127627a2683fd96e` 不变，`shuffle+drop` 同值；GameTest 190/190。没做：只有被安装过又卸载的区段才进淘汰队列，生成了但从没安装的区段（环上的）仍留着记录，数量受环限制；`completedSections` 还是线性的（1M 约 140 MB 加存档里的 long 数组）。
- `completedSections` 能否从存储推出（2026-12-05，查询，未改）：写盘的区段状态都不早于 FEATURES：`materializeGeneratedSection` 建的记录从 `Stage.FEATURES` 起，卸载时 `captureSectionState` 建的是 FULL，所以“磁盘上有记录 ⇒ 已完成 FEATURES”成立。反过来不成立：区段没有方块时不建记录（`dematerializeSection` 里 `currentHasBlocks` 为假且无数据），被清空的区段记录会被 `store.delete`，所以全空气的已生成区段在磁盘上没有记录，也没有别的东西记得它生成过（`generatedFeatureSections` 在列卸载时清）。这些区段若被推成“未完成”，之后到的写入会进待写，而它的 FEATURES 不会再跑，写入永远取不走。实测（Deep 1,000,000，下潜 120 秒）：磁盘区段记录 40966，`completedSections` 41177，只差 211（0.5%）——深世界地面以下几乎没有空气；高度向上的世界（天空全是空气）差距会大得多。所以不能用存储替代。可行的做法是按列的位集：每列一个以首个 Y 为基的 `long[]`，1M 高度每列最多约 8 KB，对 138 列约 1 MB，对比现在的 140 MB；存档改成每列写位集（读时兼容旧的 long 数组），顺带消掉每次存档写一个 860 万项 long 数组（约 69 MB）。涉及 `VanillaSectionDeferredWriteBus` 里 `completedSections` 的 9 处用法与 `PendingWriteData` 的存读。
- 区段生成标记：已完成与已知纯空气（2026-12-05）：`completedSections`（一个 long 的哈希集合）换成 `SectionMarks`，每列两个位集（COMPLETED、EMPTY，按区段 Y 从基准高度起一位一个），存档格式 `marks`（按列：列键、基准、字数、两个位集；读旧存档的 `completed` 数组并入）。EMPTY 的含义：区段完成 FEATURES 时只有空气（`markCompleted(pos, hasOnlyAir)`，两个完成点：流水线与 `commitFeatures`），或玩家把它清成空气而记录被删（`dematerializeSection`）；带方块卸载时清除（`setEmpty(false)`）。原版没有这个值，因为区块不会是纯空气，区段会：Deep 8192 地表带 325 个区段里 175 个是纯空气。已知纯空气的区段（EMPTY 且没有待写，`isKnownEmpty`）跳过 NOISE 填充、SURFACE、CARVERS、FEATURES（只填群系，光照与生命周期不变），调度器给它的任务不再要求 3×3×3 邻居到 CARVERS（FEATURES 的依赖窗口）。附带修正：空气区段被玩家清空后记录被删，重新生成会把地形带回来，现在不会。`reopenSection`/`discardSection`/`discardColumn` 清标记，重建照常生成。实测：Deep 1,000,000 下潜 4800 格，已完成 51700 个区段只占 2026 个 long（约 16 KB，171 列；原先同量级的哈希集合约 41k 项在 1M 高度外推约 140 MB，存档里还有 69 MB 的 long 数组），尺寸报告里不再出现 `completedSections`，`keysByColumn` 也不再为已完成区段加键。正确性：`gendigest` 地表带 `127627a2683fd96e`、深层带 `cc5e08ddf0277963` 在 up、shuffle+drop、保存重启后再读都相同；`up+unload`（生成后卸载全部再读）在重启后的世界里 54 个无记录的空气区段重新生成时全部走跳过；GameTest 192/192（新增 `SectionMarksGameTests` 两个）。邻居读已知空区段（2026-12-05 补测）：邻居 B 的 FEATURES 读的是生成窗口里 A 的 CARVERS 快照（`getCarversSection`），空 A 的三步体内提前返回但仍记为完成，`finishScheduledGenerationStage` 在 `achieved ≥ CARVERS` 时无条件发布它的（空气）快照，所以 B 看到的是“已完成的空气”，不会被搁置。`SectionMarksGameTests.neighbourOfKnownEmptySectionStillReachesFeatures`：先把 B 完整生成作对照，清窗口和列标记后把 A（B 上方的空气区段）标成已知空再生成 B，B 完成，A 发布了 CARVERS 快照，A 的阶段被跳过，B 的 4096 个方块与对照逐个相同（测试世界是平坦生成器，所以跳过也扩到了 FLAT）；GameTest 193/193。没量出的：跳过省了多少时间（重启后无记录的空气区段数量取决于游玩历史，本次测试只有 54 个）；同一进程里空气区段的重新生成被 `generatedFeatureSections` 挡住，这个集合只在淘汰时释放，空气区段不进淘汰队列，所以它们的条目仍线性增长（1287 项，数量受环限制，未处理）；标记仍在内存里全量保留（位集，不是按列换出）。
- 两处只增不减的“缺失”缓存（2026-12-05）：（1）`SectionStore.missingSections`（“这个区段没有存档”的笔记，只在整个世界关闭时清）：现在最后一类视图放开区段时（`viewsReleased`，和待写溢出的候选同一个事件），没有存档数据的区段进候选，每 tick 最多 64 个，仍在任何视图内的不动，其余 `forgetMissing`。代价：之后再被看到时多一次存储查询。Deep 1,000,000 下潜 4800 格（环 6/8/14）：该集合原先 1271 到 1503，现在不超过 580（尺寸报告阈值 500 以下几乎不出现），随被持有的区段数走而不是随走过的区段数；（2）`MaxYRegionFiles.missing`（每个层和区域一个路径）：按最近使用封顶 4096，同打开文件的 LRU，只是少一次 `Files.isRegularFile`。GameTest 193/193，`gendigest` 地表带 `127627a2683fd96e`（`up+unload`）与深层带 `cc5e08ddf0277963`（`shuffle+drop`）不变。判断：`generatedFeatureSections` 不需要为空气区段另外释放：它按列在列卸载时清，数量受已加载的列数限制（下潜全程稳定在 2.8k 左右，列释放后回到 1.3k），不随走过的高度增长，空气区段每次再进视图都重跑一次任务反而比留着记录贵。另一个事实：空气标记只让“已经完成过的”区段免于再生成（重启后无记录的、玩家清空的、卸载后又回来的），第一次生成时无法预知空，所以首次生成的流水线调用量没有变；要减少首次生成的调用，需要在生成前预测区段为空（高于列的最高地表与结构、列的地物计划里没有归它的候选），那是另一个改动。
- 重进世界时已生成的空气区段不再走生成（2026-12-05，这一轮的原始目标）：只跳过阶段还不够，追踪重启后读一个盒子（Deep 8192 地表带 25 列 × 13 个区段）时每次阶段运行：175 个空气区段仍各自有调度任务，加上 405 次按列的 STRUCTURE_REFERENCES 运行，其中 121 个是从落盘的 CARVERS 快照恢复后再跑一遍 FEATURES、52 个从头跑，都是在重新发现空气。改法：`requestGeneratedAccess` 在建请求前问 `isKnownEmpty`（已完成、EMPTY、没有待写）：是就 `installKnownEmptySection`，用生成器的群系源给这个位置填群系，建一个空区段，以 CARVERS 和 FEATURES 两个快照（后者是副本，邻居的 FEATURES 读 CARVERS 那份）发布到生成窗口，补上晚写入，请求当场完成，不进调度器、不要列元数据、不跑结构步骤。有待写的区段、DEBUG 与不支持的生成器仍走原路。实测（Deep 8192，新世界生成两个带后 `up+unload` 全部卸载再停服，重启后再读同一个盒子）：生成任务 0（之前这个场景是 175 个区段的任务加 580 次阶段运行），直接安装 121 个（另外 54 个有记录，从记录读），两个带的哈希仍是 `127627a2683fd96e` 与 `cc5e08ddf0277963`；GameTest 194/194（新增 `knownEmptySectionInstallsWithoutGeneration`）。同一进程内空气区段本来就不重生成（生成记录留着），这一改动针对的是重启后和被淘汰/被玩家清空后的再进入。
- 1 格抖动的残余释放找到并修掉（2026-12-05）：此前每半程仍释放约 15 个区段、再装回 15 个（`maxy hysteresis 4 6 10`）。归因：把 `materializations` 改成在 `materializeSection` 里计所有路径后，第二半程装回 15 个，调用方全是 `advanceGeneratedSectionLifecycles`，不是视图安装；在移除持有者处按相对坐标记录：同一个区段（相对中心 (-6,-1,-2)，离中心 6，不可见）每次都是“远环持有者被移除”，再被“远环持有者加入”。原因是远环的滞回只盖外沿：`FarRingSections.compute` 对上一轮持有的区段只在 `outer < 距离 ≤ far+H` 内保留，中心走一步后这个区段离中心 7→6，进了外环；它不可见，外环不持有它，远环又因为距离 ≤ outer 不要它，于是被释放，退一步又回到远环再装一次。改法：上一轮持有的远环区段在 `outer - H < 距离` 时也保留（内沿的滞回），它进了外环但不可见时保留到离外环边界再深一格为止。实测（Deep 8192，圈 4/6/10）：1 格抖动第二半程 装入 0、释放 0（原先 15/15），1 个区段抖动第二半程 0/0（原先 6/8）；静止仍是 0/0；2 个区段仍在滞回之外（报告不判）；GameTest 194/194。顺带：`materializationCount` 现在统计所有路径（生命周期推进、按需访问和视图安装），不再只统计视图安装。
- 深层矿脉的重复（2026-12-05）：矿脉不是 feature，是噪声路由里的 `OreVeinifier`（`vein_toggle`、`vein_ridged`、`vein_gap` 三个密度函数，在 `NoiseChunk` 里逐方块填充），所以不走 `bottomDensity` 那套 feature 副本；深层靠 `DeepBands.foldVeins` 把 y 折回原版 [-64,0)。重复有两个原因：（1）水平偏移是 `(带序号+1) * 4096`：矿脉噪声（`ore_vein_a/b`，单八度，频率约 1/32）用的 `ImprovedNoise` 晶格周期是 256，水平周期约 8192 格，4096 的倍数每隔一个带就回到同一点，隔一个带（128 格深）的矿脉形状几乎原样重复（旧偏移下的普查：粗铁块按 16 格一行统计，新旧偏移的行分布高度相关，零值的行都一样）；（2）y 取 `floorMod(y, 64)`，铁矿脉窗口（-60 到 -8，边缘还会变稀）在每个带里的位置完全相同，每 64 格出现同样的无矿段。改法：每个带的窗口（52 格）在带内按带序号哈希取 0 到 12 格的高度偏移，带外无矿脉；水平偏移改为每带按哈希取的两个 24 位数（X、Z 各一个），不再是 4096 的倍数。矿脉总量不变（窗口仍是 52/64）。验证：256×256 范围粗铁块普查在新偏移下与旧的不再相关（带间各不相同，有的带在该范围内没有矿脉，原版矿脉本来就成片出现）；深层带 `gendigest` 自下而上与 `shuffle+drop` 的哈希相同，新的基线是 `cc5e08ddf0277963`（旧 `2e95c93f82756fe1`，地表带 `127627a2683fd96e` 不变）；GameTest 190/190。没做：铜矿脉（原版 y 0 到 50）在深层仍没有，深层只有铁矿脉窗口。
- 圈层滞回的归因与实现（2026-12-05，`maxy hysteresis 4 6 10`，Deep 8192）：归因（持有者事件按来源计数，每 600 tick 一个阶段）：1 格抖动时内圈盒新增 4779 次（每次穿边界约 80，正是盒的一个面），盒释放 0（离开盒的区段都转成外圈持有者），外圈持有者新增 6411、移除 11212，远圈新增 88、移除 30；所以 12568 次“安装”和 6650 次释放几乎都来自外圈持有者的进出，盒本身和远圈不是主因，外圈 200 tick 的宽限也不覆盖“离开圈边缘”。实现（空间滞回，H = `FarRingSections.HYSTERESIS` = 1，没有定时器，不扩大加载范围，只延迟“离开”）：（1）刚离开内圈盒、距离不超过外圈半径 + H 的区段仍作为外圈持有者；（2）视图搜索时，之前已持有、距离在外圈边缘之外 H 以内的外圈持有者留下；（3）刚离开内圈盒、距离在内圈边缘之外 H 以内的区段留下（不管可见与否，记在 `boxLeavers`），超过 H 或回到盒内就移除。结果（后半段，每 300 tick）：1 格抖动释放 3432 → 15（每次穿边界约 114 → 0.25），真实物化 0；跳 1 个区段 872 → 8；平均 tick 时间 6.45 ms → 约 5.2 ms（静止 4.4 ms，滚动平均有噪声）。跳 2 个区段超过 H，后半段释放仍有约 1235（2189 → 1235，主要是距离 8 与 12 的远圈表面区段 1507 与 558 次、距离 6 的 194 次），要盖住需要更大的 H 或远圈自己的滞回，没做。代价：刚离开的盒外一层区段留着直到走远 H，静止后最多多持有一个面（约 169 个）；竖直下潜 2400 格稳定堆 394 到 401 MB，对比无滞回 382 到 397 MB。GameTest 190/190。`installs` 计数包含对已加载区段的重复安装（视图票的升级），所以测试改用真实物化计数 `materializationCount`；`holderEventCounts`、`dematerializedByDistance` 是开发用计数。
- 竖直飞行后内存不降的原因与淘汰（2026-12-04）：`dematerializeSection` 把区段对象放回 `SectionStore`（`data.setSection`），一直留到整列卸载，所以一个竖直飞过很多区段的列会把经过的每个区段都留着，内存随飞过的高度增长而不是随加载的区段数。改法：区段卸载时进入待淘汰队列，每 tick 最多检查 64 个；没有视图持有、没有访问、没有待写和延迟写、没有待发网络包（有则下一 tick 重试）时，脏的先 `store.save`（存储在调用处序列化，读到的是自己的待写，同原版 IOWorker），再从 `SectionStore` 和列索引里移除；之后谁要用，走 `SectionStore.load` 从存储读回，和从来没进过内存的区段一样。实测（Deep 1,000,000，竖直向下 2400 格，环 6/8/14）：飞行中 `SectionStore` 内的区段 19.8k → 约 2.5k；稳定后堆约 420 MB（原先 514 到 537 MB）；飞 30 秒的稳定堆 387 MB，飞 60 秒 420 MB，差的约 33 MB 几乎都是延迟写的增长，见下一条。正确性：`maxy gendigest` 自下而上两个带仍是 127627a2683fd96e 与 2e95c93f82756fe1；GameTest 190/190（10 个断言“卸载后数据仍在 `SectionStore` 内存里”的测试改成 `store.load`，另有 3 处 `saveSectionsForChunk(...) > 0` 改成不要求，因为淘汰时已经写过，读回来的数据不脏）。
- 延迟写随飞行高度线性增长与溢出（2026-12-04）：同一次竖直飞行里 `deferred pending`（`pendingBySection` 里的待写）30 秒约 10.6 万、60 秒约 20 到 26 万（约每格 96 个），来源是边缘列的地物写进还没生成、也不会生成的区段（深处，远圈只要地表），为了和生成顺序无关必须保留到目标区段生成时，不能丢；1M 高度飞完是 GB 级。改法：无视图持有的区段的待写溢出到磁盘，一个目标区段一条记录（`PendingSpillStore`，目录 `maxy_spilled_writes`，布局同区段文件，按 Y 分层），目标区段的 FEATURES 取走待写（`drain`）时先读回合并（内存里的更新，来源优先级同 `publish` 的规则）并删除记录。需求决定而不是时间：区段在写入到达时、以及最后一个视图放开它时（玩家、模拟、方块模拟、强制视图的移除）成为候选，每 tick 最多处理 32 个，仍被任何视图持有的丢出候选，放开时再回来。第一版把“列已加载”和“列在工作集内”也算持有，飞行中溢出几乎为 0（工作集的 1 格滞回正好盖住边缘列的邻居），所以持有判定改成区段级的 `isWithinAnyView`。实测（Deep 1,000,000，竖直 2400 格，环 6/8/14）：待写数 30 秒 3.4 万、60 秒约 20 万 → 全程 1 万到 1.7 万，不随高度增长；飞 60 秒的稳定堆 424 MB → 382 MB，飞 30 秒 387 MB，两者持平；溢出 5923 个区段，读回 1722 次，没有异常。正确性：`gendigest` 自下而上两个带 127627a2683fd96e、2e95c93f82756fe1，随机顺序加每读一个区段就丢上下文（`shuffle+drop`）仍是 127627a2683fd96e，溢出目录有区域文件，说明用到了溢出；GameTest 190/190。没处理：`completedSections`（每个生成过的区段一个 long，只在 `discardSection` 里移除）和 `keysByColumn` 仍随生成过的区段数线性增长，1M 高度量级约一百多 MB，没有量；`MaxYRegionFiles.missing` 对每个 (Y 层、区域) 记一个缺失路径，同样随高度增长。
- compat probe 回归（2026-12-04，`/maxy compat 0 0 4 8`，四个 mod 集）：litho 0、tb 0、ru 3、yung 3 个方块不一致，生物群系都是 0。扩大位置后发现不一致在原版地形上也有，与 mod 无关：yung 世界 (16,16) 一列 y 86–87 的 3 个方块（MaxY 灰化土，原版草方块），(100,124) 一列 y 49–56 共 21 个方块（MaxY 水，原版压缩冰，位置像冰山的表面规则）。在只保留 seed 的干净世界上当前版本与 1.0 工作刚开始时的提交 `a4edbe7` 逐方块相同的结果，所以不是 1.0 期间引入的回归，是以前没探到这些列。原因未查（地形/表面阶段，`SurfaceSystemMixin` 一带），原因在下一条查清并修掉
- compat probe 不一致的两个原因（2026-12-07，纯原版 seed 12345，无 mod，`maxy compat 0 0 4 8`：3 个方块；`100 100 4 8`：21 个方块；原来的 ru/yung 结果是同一批列）：（1）原版 `Climate.RTree.search` 从本线程上一次的结果开始查，两个群系与目标点同距离时取上一次的那个，所以平局点上的群系取决于这个线程之前查过什么。探针里同一个 quart (63,20,67) 连续几次分别答 dark_forest 和 old_growth_spruce_taiga，MaxY 与探针的原版一侧各自有不同的查询历史，灰化土（只出现在老林云杉泰加林）与草方块的 3 个方块就是这样来的；新增 `ClimateTieMixin`：每次查找都从树根开始，平局由树决定，不受历史影响。只有精确平局的结果会变，原版在那里本来没有定义；同一探针的 MaxY 一侧与原版一侧用时没有可测的变化（四组各 16 列，59/66/51/58 对 63/66/55/63 ms 每列）。（2）`SurfaceSystemMixin`：目标区块的 `getHeight` 返回列数据里的 `Heightmap` 第一个空位（比 `ChunkAccess.getHeight` 大 1），所以 SURFACE 开头的 `k1 = getHeight(WORLD_SURFACE_WG)+1` 偏高 1：海洋列在 y=64（quart 边界）取群系，得到雪滩而不是原版 y=63 的冻洋，冰山扩展整个没有执行（21 个方块：水而不是压缩冰）；k1 同样是碎屑岩峡谷柱子和冰山的高度参数。现在第一次读取在目标区块上减 1，第二次（循环起点）不动：循环起点多一格空气不改变结果，原来的方块一致性测试也依赖它。修后六组各 16 列（共 96 列、2304 个区段）0 个方块、0 个群系不一致，全部 GameTest 198/198。没有覆盖的是带 mod 的集合重跑（tb/litho/ru/yung）：它们的不一致与这两条同源，没有逐个重测。

## 3. 支柱 B：三圈视距

现状：一个 view 盒（`viewDistance` × `verticalViewDistance`），其中生成按 `VisibilityOrder` 排序（3×3×3 → 可视 → 其余）。三圈就是把“排序”变成“规则”，并新增超距离圈。

### B1 配置与同步

- 服务端 `Config`：`innerViewDistance`、`innerVerticalViewDistance`、`outerVerticalViewDistance`、`farViewDistance`、`farVerticalDistance`（D2）；`outerViewDistance` 直接取原版 view-distance。约束：`simulation ≤ inner ≤ outer ≤ far`，模拟距离夹到内圈。
- 客户端请求值（`requestedViewDistance` 同理）按服务端上限夹取；`VerticalViewPayload` 扩展为三圈参数包；`MaxYConfigScreen` 加对应项。
- 顺手清理 `Config` 里 NeoForge 模板遗留项（`logDirtBlock`、`magicNumber`、`items`）。

### B2 服务端三圈 ticket 模型

- `SectionTrackingView` 由一个盒变为 inner 盒 + outer 环 + far 环；`SectionDistanceManager` 的 source 只覆盖 inner 盒（完整加载 + 按 simulation 分层 tick）。
- outer 环：可视集合 = `VisibilityOrder` 洪泛（已有），到达的区段请求生成到 FULL 并发送；不可视的不生成、不加载。
- far 环：每列取 `ColumnMetadata` 的地表区间 `[min, max]`（含 3×3 邻列以覆盖悬崖面），生成这些区段 + 其上 `featureWriteRadiusY` 个区段（树冠等）；再往上视为空气，**不生成**，只给客户端发一个“本列 Y ≥ h 为已知空气”的标记，让雾不覆盖。
- outer/far 区段在服务端是“生成 → 发送 → 释放”：不保留 holder（数据已在 `SectionStore`），服务端记录每个玩家已发送集合以便后续方块变化下发。否则 far 圈的服务端内存会随半径平方涨。
- 环切换带滞回（例如退出某环 2 区段后才降级），防止边界抖动反复生成/卸载。
- 生成确定性：只生成部分区段（可视/地表）再补全，必须与一次性完整生成结果一致 —— design 12 的顺序无关性测试需要加“先 far、再 outer、再 inner”的路径。

### B3 性能工作

- `orderViewGeneration` 每 5 tick 对整个 view 盒做全量 BFS，外圈半径 32、垂直 16 时约 14 万区段/玩家，不可接受 → 增量 BFS（只在面掩码变化或玩家跨区段时局部重算）。
- 空气区段快路径：生成后全空气的区段只存一位，不建 holder、不存 `LevelChunkSection`，网络上只发标记。开放天空在 outer 环里大量是空气，这一步决定 outer 环成本。
- far 环的生成预算单独计，优先级低于 inner/outer（`SectionGenerationScheduler` 加一级优先队列），保证近处永远先完成。
- 保留现有 open item：列卸载时持久化 FEATURES 前的中间结果（否则在环之间来回移动会重复生成）。

### B4 客户端

- 客户端列缓存半径改为 far 半径；原版/Sodium 渲染距离上限 32 需要放开（mixin `Options.renderDistance` 范围、Sodium 选项），far 圈默认建议 ≤ 64 区块。
- far 圈不是 LOD，是真实区段；更远需要 LOD（Distant Horizons 类）留到 1.x。
- `FrontierFog`/`GapFog` 以“已知空气”标记区分“未生成”和“确定是空气”。

### 方块雾气规则（冻结，2026-12-06）

- 范围：方块雾 = `GapFog`（客户端设置“方块雾气”）。出现与消失的规则只有这一条：一个缺口（视野内、周围已到达、自身未到达的区段）的雾，**固定 10 tick（500 ms，按墙钟，暂停时也走完）线性出现**，缺口不再是缺口（区段到达、离开视野或离开外圈形状）时**固定 10 tick 线性消失**；没有出现延迟；出现或消失到一半又反向时，从当前程度接着走，不跳变。
- 实现：缺口集合每 4 tick 刷新一次（`FrontierFog` 的测量节拍不变），集合变化即成为新的目标。场（3D 纹理）每个格子有“当前值”和“目标值”两个值，用一个标度（`GapField.virtualOf`：不透明度本身，不是距离——着色器的雾在距离上是非线性的，雾体只在种子距离 16 到 26 格之间变化，按距离线性动画的大部分时间看不出变化）：新目标从“此刻显示的值”出发，每个格子在 10 tick 内按余弦缓动 `(1 - cos(π·进度)) / 2` 走向新目标的值，而不是先降到 0 再重新升起；旧雾淡出与新雾淡入因此同时进行，缺口种类变化（有地形在后面/没有）也一样。场在单独的线程里算（距离变换约几毫秒，每次新目标一次；每帧只做逐格插值），渲染线程只上传最新一帧（每次约 0.1 ms）。相关单元测试：`GapFieldTest`。
- **以后出现其他问题（缺失、加载、遍历、性能）一律不得通过修改雾气逻辑解决**：不改这 10 tick、不加延迟、不改缺口判定（`FrontierFog`/`GapFog`/`GapField`/`FogControl` 的方块雾部分）。问题在雾之外找原因。

## 4. 阶段与顺序

每个阶段结束都要：编译 + 单元测试 + 全部 GameTest + compat probe 回归 + 一次用户客户端实测（Sodium/Iris）。

| 阶段 | 内容 | 依赖 | 粗估 |
|---|---|---|---|
| **M0 收尾 0.x** | 提交/整理当前未提交项；修 open items（hole heightmap、pre-FEATURES 持久化、SampleDensityCondition 线程安全）；Config 模板清理 | — | 1 周 |
| **M1 三圈视距（B1-B4）** | 不依赖无限 Y，在现有 2048 世界上就能做完并交付体验 | M0 | 3-4 周 |
| **M2 决策 + spike** | 拍板 D0/D1/D2；字节码扫描工具；A2 窗口化 spike（只做 `LevelChunk.sections` + 一个 mod 集回归） | M0 | 1-2 周 |
| **M3 列 facade 窗口化（A2/A3）** | 服务端全部按高度分配点窗口化；仍在 2048 世界上回归 | M2 | 4-6 周 |
| **M4 客户端窗口化（A5）** | 客户端 + Sodium/Iris | M3 | 2-3 周 |
| **M5 放开高度（A1/A4）** | BlockPos 重打包（本身很小，主要是边界截断和 mod 扫描）、维度高度放开、深层生成到 -1,000,000、`maxy:infinite` 世界类型 | M3, M4 | 3 周 |
| **M6 1.0 验收** | 第 5 节清单；性能对比；mod 兼容名单 | 全部 | 2 周 |

**M0 进展（2026-11-22，分支 `dev/1.0.0`）**：
- 模板配置清理：已提交 `90925ce`。
- SampleDensityCondition 线程安全：已修。Lithostitched 的表面规则条件在 `apply` 时拿到每列共享的 NoiseChunk，`test` 时直接 `densityFunction.compute`，密度函数缓存非线程安全。`SurfaceSystemMixin.maxy$serialiseSharedNoise` 把同一列的 `buildSurface` 放在 NoiseChunk 监视器下执行；列之间仍并行。单元测试 172 项通过；GameTest 161 项中 4 项失败（runtimetracksactivesections、multiviewcolumncapacityisreported、viewwindowequalsexplicitradiusnotsectionscount、movingviewfrombottomtotopkeepsnewsectionsactive），撤掉本改动后同样失败，属于分支已有问题（视图垂直半径期望 5 个区段，实际 21；疑似与 `run/config/maxy-common.toml` 的 verticalViewDistance=11 有关，未确认）。未在真实 litho 包上复现竞争，验证为代码审查 + 回归。
- hole heightmap：已固化（用户决定，2026-11-22）。超出窗口的空洞不作为地表：窗口内找不到方块的列保持最小建筑高度，生成内容（区段装入的高度图刷新）不再抬高或降低它；玩家放置的方块仍会抬高（与原版一致）。实现：`SectionRuntime.isHole` + `updateHeightmapsForSection`，`ColumnNoiseWindow` 文档已同步。未覆盖：FEATURES 内的实时高度 `VanillaSectionFeatureRegion.liveHeight` 仍会被同一列前面放置的特征抬高，这一路径若要统一需另行决定；无专门 GameTest（构造空洞需要自定义窗口）。
- pre-FEATURES 持久化：已实现（2026-11-22）。window 中 pre-FEATURES 的内容只有 CARVERS 快照（NOISE/SURFACE 不发布），FEATURES 的邻居和本区段都读它。区块卸载时把该列的 CARVERS 快照按区段 Y 写入 `maxy_carver_snapshots`（`CarverSnapshotStorage`，每列一条记录，序列化复用 `SectionSerializer.encodeSection`），加载时恢复到 window；已装入（内存或磁盘）的区段跳过恢复。卸载只在本会话写过或恢复过记录的列上删除记录。测试：`CarverSnapshotStorageGameTests` 通过（重开后按列读回、删除不影响邻列）。端到端验证（2026-11-23，专用开发服务器，RCON 驱动，`/maxy carvertest`）：区块 (1700,1700)、区段 Y=-3 装入后，Y=-2 的 CARVERS 快照留在 window；列卸载后快照从 window 消失（卸载后 2 秒检查），重新加载后从磁盘恢复，哈希与卸载前一致（`1cb2e8e1…`）；FEATURES 改动 32 个方块，最终哈希 `e9abc1e6…`。关闭持久化的对照服（相同种子和脚本）得到相同的最终哈希，结果一致。过程中修正了两个测试缺陷：Y=4/5 为空气，比较无意义（现已加 changedByFeatures 指标）；卸载事件略晚于 `hasChunk`，测试需要等待 40 tick。
- 旧测试编译失败：`ColumnFeaturePlanStateTest` 引用的 `ColumnFeaturePlanState` 在 `50ebbc0` 被删除，测试未删，导致 `gradlew test` 无法编译（`master` 上已有）。已删除该过期测试；单元测试 172 项全部通过。

**M1 进展（2026-11-23）**：
- 视距定义（2026-11-23 用户决定，取代 D2）：内圈 = 原版 view-distance；外圈与超距离是两个独立的服务端设置，默认 10 和 15，在同一配置窗口中以滑条设置；外圈小于内圈、超距离小于外圈时对应规则取消；三圈互斥，外圈以内不执行固定加载地表区段的逻辑；各圈竖直范围与其水平距离一致（按区段计，不单独设置，待确认）。
- B1 已按上述定义完成（尚未接入运行时）：`ViewRings.of(viewDistance, outer, far, simulation)`，取消规则见代码；配置 `outerViewDistance`（默认 10）与 `farViewDistance`（默认 15）；单元测试 178 项通过；GameTest 仍是那 4 项已知问题。`verticalViewDistance` 仍被运行时使用，在 B2 中移除。
- GameTest 回归：162 项，仍是那 4 个已知的分支问题（视图垂直区段数，期望 5 实际 21）。这 4 个测试与视距直接相关，B2 接入三圈后需要一并处理。

**M1 B2 进展（2026-11-23）**：
- 运行时接入：玩家视图盒子取远圈（同一套 holder/ticket），竖直范围与水平距离一致（`verticalViewDistance` 已删除）；内圈 = 玩家请求的视距；模拟范围不超过内圈。
- 生成准入按圈层（`ViewRings.ringOf` + `ringVerdict`）：内圈总是准入；外圈只在可见时准入（可见性由 VisibilityOrder 在外圈半径内计算），不可见的 wish 保留；远圈只准入地表及其以上的区段（列内最低地表与区段顶部比较），地表以下的 wish 丢弃。
- 单元测试 180 项通过；GameTest 162 项全部通过（之前的 4 项分支问题随竖直范围改动消失）。
- 偶发失败：`sourcesectionunloadstopslightingactiveneighbor` 在一次运行中失败（期望块光 DataLayer 被移除），重跑通过，待排查（光照时序相关，与准入逻辑无直接关系）。
- 远圈 holder 改为只在地表范围内实例化（2026-11-23）：视图盒子只取外圈；远圈每列只为地表最低到最高之间的区段创建 holder（`FarRingSections`，列元数据未就绪的列待定后重算），即约 (2·far+1)² × 地表层数，不再是 31³。远圈准入只检查 holder 是否存在。单元测试 184 项、GameTest 162 项通过。
- 外圈 holder 改为只为可见区段实例化（2026-11-23）：玩家视图盒子只取内圈；外圈的 holder 是可见性搜索（VisibilityOrder，每 5 tick 刷新）到达的外圈区段。未装入的区段结束搜索但自身可见，所以生成从内圈向外逐层扩展，不可见的外圈区段没有 holder。可见集合同时用于生成顺序。GameTest 162 项通过（没有玩家，可见性路径未覆盖）。
- 假玩家视距测试（2026-11-23，`/maxy viewtest <x> <z> <viewDistance>`，专用服务器，放置 FakePlayer 并由服务端正常的每 tick 视图更新驱动）：视距 6 时，内圈 2197/2197 加载；外圈 holder 5455 = 可见区段 5455 = 已加载 5455（可见区域从 1358 逐层扩展到 5455）；远圈 holder 781 全部加载，列地表范围全部就绪。结果 PASS，无 ERROR。为此修正：假玩家没有网络通道，`hasChannel` 会 NPE（改为 `PlayerChannels.hasChannel` 统一检查）；远圈与外圈的 holder 所在列用 START 视距 0 票据保持加载（只用于外圈和远圈，内圈仍靠原版视距加载），否则远圈列永远不加载。单元测试 184 项、GameTest 162 项通过。
- 多假玩家（`/maxy viewtest <x> <z> <vd> <players> <spacing>`）：3 个玩家、视距 6。间距 32（圈层强交叉）：9987 个 holder 位置，其中 8464 个被两个以上视图共享，共享记录与列引用计数不一致数均为 0；第一个玩家离开后只释放他独占的 holder（9987 → 9238），其余玩家全部保持加载；全部离开后 holder、列引用、共享记录清零。间距 1000（不交叉）：共享为 0，三人的内圈、外圈、远圈全部加载，不一致数为 0。两项 PASS，无 ERROR。交叉时 holder 不重复计算，3 人的 holder 总数约为单人的 1.1 倍（不交叉时约 3 倍）。观察：外圈与远圈的加载是逐层推进的，3 人约需 1500 tick（约 75 秒）才全部稳定。
- 视距设置改版（2026-11-23）：外圈与超距离从服务端配置移到视频设置，与内圈（原视距滑条，改名“内圈”）同一界面以滑条设置；原版视距取三者最大值，用于客户端请求、单人服务端视距与绘制距离。客户端把三个值通过 ViewRingsPayload 发给服务端，服务端按玩家使用，缺省 10 和 15。待真人测试确认：滑条位置、中文名称覆盖（assets/minecraft 语言文件）、Sodium 的绘制距离读取方式、专用服务器的 view-distance 上限（原版按服务器 view-distance 截断追踪半径，专用服务器需要不小于超距离）。
- 实机反馈修正（2026-11-23）：(3) 圈层切换的重载：原先远圈与外圈各自增删 holder，位置在两圈之间移动时会被移除再加回；内圈 box 与圈层共用玩家标记，圈层移除时可能删掉内圈仍需要的 holder。现在每个玩家只有一份圈层 holder 集合，一次 diff 完成；外圈可见区段保留 200 tick 宽限，远圈有 1 格滞回；圈层移除只释放自己的声明，内圈仍需要时保留标记。单元测试 186 项、GameTest 162 项通过。(6) 深渊：服务端在深渊中心 (650,750) 的视距 3 测试中，远圈 holder 1164 个全部加载、外圈 8918 个全部加载，XZ 方向的远圈在服务端正常。若客户端仍看不到 XZ 远圈，原因在追踪半径或客户端的雾，待确认。
- 实机反馈（第 1 项）：Sodium 视频设置增加外圈与超距离两条滑条（内圈即 Sodium 原有的渲染距离滑条，名称由原版语言键改为“内圈”）。位置为左下角，待游戏内确认。第 2、4、5 项（雾）的原因：GapFog 把“视野内、周围已到达、自身未到达”的区段当成缺口画雾；远圈只有地表区段有 holder，地下的远圈区段在客户端永远不会到达，于是地下出现雾、远圈缺失处被画成方块雾。雾的形状又由已到达的区段实时测量（FrontierFog 每 4 tick），移动时到达与离开导致形状抖动（第 2 项）。修复需要客户端知道服务端的期望集合（或远圈地表范围），属于设计选择，待确认。
- 未验证：远圈 holder 所在的列未加载时，是否会触发列加载，需要在有玩家的服务器上测试（GameTest 没有玩家）。
- 未完成（B3）：远圈区段的“发送后释放”（远圈 holder 的数据在发送给客户端后是否保留），以及滞回。
- 未完成：B2 没有滞回（边界抖动时的反复生成/卸载）；这些在 B3 前后处理。

**M1 收尾与 M2 进展（2026-11-23）**：
- 三圈视距主体开发暂时结束（用户决定），提交 `6e00307`；远圈滞回、发送后释放等未完成项留到后续。
- M2 字节码扫描：`scripts/scan-packed-longs.py`（javap -c，标记同时含 long 位运算和 BlockPos/SectionPos/ChunkPos 引用，或含宽度常量的类）。扫描 run/mods、run/compat/jars、MaxY 编译输出共 3666 个类。结果：
  - Sodium：OcclusionCuller、NormalPlanes、LevelBiomeSlice 对 SectionPos 做位运算；P1 只改 BlockPos，不受影响。
  - YungsApi `ColPos`：把 (x, z) 两个 int 打包进 long（列键，不是 BlockPos 布局）；不受 P1 影响。
  - MaxY `SectionPosKey`：自有 22/20/22 区段键布局；不受 P1 影响。
  - MaxY `SectionRuntime`、`SectionSerializer`、`ChunkStatusTimeline` 等：只调用 BlockPos/SectionPos 方法或做 16 位字段打包，误报。
  - Iris、其余 compat jar、vineflower：0。
  - Lithium 0.15.4、C2ME 0.4.0-alpha.0.124（2026-12-06 下载，`run/compat/perf-mods`，C2ME 要先解开 `META-INF/jars`）：扫描没有自己拆 `BlockPos` 的代码（Lithium 两个被标出的类，一个是 `ChunkPos` 的 long，一个是区段内局部坐标 `& 15`；C2ME 一个 `ChunkPos`），打包布局不影响它们。但两者都有别的不兼容，见下一条。

**性能 mod 兼容（2026-12-06，服务端，Deep 8192，`scripts/server-walk.sh` 的 `MODS`/`CONFIGS`）**：
- Lithium 默认配置不能用：它的 `Level.getBlockState` 内联和碰撞扫描等直接读 `ChunkAccess.getSections()`，稀疏区块里这是空数组，`ColumnAccessGuard` 的契约检查在每次 `getBlockState` 就抛 `SectionContractViolationException`。字节码里调用 `getSections` 的 Lithium 功能：`world.inline_block_access`、`entity.collisions`、`ai.non_poi_block_search`、`world.explosions.block_raycast`、`world.raycast`（`ai.pathing` 与 `util.block_tracking` 默认就是关的，不关会同样读数组）。这五项在 `lithium.properties` 里设为 `false` 后：两个带的 gendigest 与基线一致，viewwalk 300 秒无错误。
- C2ME 默认配置不能用：`vanillaWorldGenOptimizations.useDensityFunctionCompiler`（密度函数编译器）要求缓存实现 `IFastCacheLike`，MaxY 的 `VanillaColumnWindows$LastColumnCache` 不是，区块加载时 `ClassCastException`（`Error upgrading chunk ... structure_starts`，区块生成失败）。关掉后深层带哈希一致，但地表带哈希变成 `68314a91ffc0465f`（基线 `127627a2683fd96e`）：再关 `optimizeAquifer` 后地表带回到基线（`optimizeStructureWeightSampler` 保持默认也一致，已单独验证）。所以 C2ME 需要 `useDensityFunctionCompiler = "false"` 和 `optimizeAquifer = "false"`；其余项（区块系统重写、IO、不 tick 视距等）默认开着，上述两个带与 300 秒 viewwalk 一致。C2ME 的配置值要写成字符串（`"false"`），并且要给完整配置文件，只写一个键的文件会被重写成默认。
- 两者一起（以上两份配置）：gendigest 两个带一致，viewwalk 300 秒无错误。没有测：客户端，有玩家的服务器（碰撞、实体、寻路、爆炸都在关掉的功能里，行为回到原版），保存重启，竖直移动，C2ME 的 `optimizeAquifer` 为什么改变地表带结果（C2ME 声称与原版一致，可能是 MaxY 的 aquifer 处理与它的实现不同，未查）。
- 决定（2026-12-06）：C2ME 放弃兼容（它的核心就是被 MaxY 替换的生成器）：`neoforge.mods.toml` 声明 `c2me` 为 `incompatible`（`reason` 写明原因），实测带着 C2ME jar 启动时 FML 在预加载阶段拒绝，提示 “Mod maxy is incompatible with c2me”。Lithium 的 5 项读 `getSections()` 的功能能否改调用点，见下一条的分析。
- Lithium 能否换调用点（字节码分析，0.15.4）：5 项里读 `getSections()` 的地方一共约 10 处，都是“按 Y 取单个区段”（`getSections()[getSectionIndex(y)]`）：`inline_block_access`（`Level.getBlockState`、`LevelChunk.getBlockState`/`getFluidState` 都是 `@Overwrite`）、`entity.collisions`（`ChunkAwareBlockCollisionSweeper` 3 处、`LithiumEntityCollisions` 1 处）、`ai.non_poi_block_search`（`CheckAndCacheBlockChecker`、`MoveToBlockGoalMixin`、`BlockSearch`）、`world.explosions.block_raycast`（`ExplosionMixin.traverseBlock`）、`world.raycast`（`BlockGetterMixin$1.getBlock`）；`ai.pathing` 两处。没有缓存整个数组的做法，但 `block_tracking`（默认关）的 `SectionedBlockChangeTracker` 对所有区段注册监听（整列循环），`non_poi_block_search` 的 `FixedChunkAccessSectionBitBuffer` 用 `BitSet` 按区段范围分配（大小没有逐行确认）。`@Overwrite` 在合并之后才打注入点，所以 MaxY 对 `LevelChunk.getBlockState` 的 HEAD 注入对 Lithium 的版本同样生效，只有 `Level.getBlockState` 绕过了它。换调用点的代价：数组读取不能用 `@Redirect` 改，只能整段重写这十来个 Lithium 方法，绑死 0.15.4 的字节码；被覆盖的原版算法（碰撞、射线、寻路）要自己重新实现。没有做。
- 决定（2026-12-07）：Lithium 的 5 项固定关闭，用 Lithium 自己的覆盖机制，不用 mixin：`neoforge.mods.toml` 根部的 `["lithium:options"]` 表写 5 个选项为 `false`（Lithium 的 `NeoForgeMixinOverrides` 读每个 mod 文件里的 `lithium:options`）。实测：没有 `lithium.properties` 时 Lithium 报 “5 override(s) found”，viewwalk 30 秒无 `SectionContractViolationException`；用户在 `lithium.properties` 里写 `=true`（`mixin.world.raycast`、`mixin.world.inline_block_access`）同样被覆盖，没有违例。Lithium 没有配置界面（只有 `lithium.properties` 文件），所以没有开关可以变灰；文件里的 `true` 被忽略。
- 现状下用户装了这两个 mod 又不改配置，服务器会直接出错。可行的缓解：启动时检测并明确警告，或在 MaxY 管理的维度里让这些路径回到原版（未做，待决定）。
- A2 工作量估计（MaxY 源码中的出现次数）：getMinBuildHeight 115、getHeight 109、getSectionIndex 55、getSectionsCount 53、getSections 21、getMaxBuildHeight 17。

- D1 已拍板（2026-11-23）：向下按推荐（DeepBands + 低频噪声），向上默认空气，边界按原版处理。
- A2 调用点盘点（NeoForge 21.1.265 合并 jar，7942 个 net.minecraft 类，javap 直接字节码引用）：`getMinBuildHeight` 系列约 170 处（Level/LevelHeightAccessor/WorldGenLevel/ServerLevel/ClientLevel 等声明类型），`getSectionsCount` 9 处，`getSections` 12 处，`getSectionIndex` 4 处，`getSectionYFromSectionIndex` 6 处，`getMinSection/getMaxSection` 约 25 处。直接引用只统计了字节码里显式出现的名字，子类和接口间接调用不计，实际影响面更大。
- 结论：窗口只能放在列（`LevelChunk.sections` 与 `getSectionsCount`/`getSectionIndex`），维度级的 `getMinBuildHeight` 必须保持逻辑范围（按 A1 放到 ±1,000,000），否则 170 处要逐个改。A2 spike 的语义待确认（见本节 A2）。

**A2 spike 进展（2026-11-23，未完成）**：
- 第一版（窗口：数组缩短，索引随窗口移动）开启后 69/163 个 GameTest 失败。原因：窗口索引在扩张后失效，持有旧索引或旧数组引用的代码写错位置。
- 第二版（惰性槽位，当前实现）：数组保持整列长度，索引与原版一致、永不移动；槽位在写入、访问、读取时才分配（`ColumnWindow.cover/sectionAt`）；启用时释放纯空气区段。`hasUsableChunkSection` 对惰性槽位返回可用。
- 结果：关闭（默认）时 163/163 GameTest、207 单元测试通过；开启（`-PmaxyColumnWindow=true`）时 163/163 GameTest 通过。compat 探针（srv-litho，4x4 区块，Lithostitched + Terralith）开启时 0 方块、0 群系不一致。
- 之前“全部通过”的结论不成立：第一版的构造器注入只命中 2 参构造器，窗口根本没有作用于原版区块。
- 分配来源的修复：`findBlockLightSources`（经由 `ImposterProtoChunk` 的 `findBlocks`）逐段遍历整列，改为跳过未分配和纯空气的槽位，判定与原版相同；`ChunkSkyLightSources.findLowestSourceY` 的只读访问不再分配槽位（`ChunkSkyLightSourcesMixin` 重定向）。
- 量化（专用服务器，srv-litho，同一世界，新加载的区块，`/maxy slots x z n`，只加载不读取）：
  - 惰性开启：8x8 区块 0/1536 个槽位已分配；6x6 区块 1/864。
  - 默认关闭：8x8 区块 1536/1536；6x6 区块 864/864。
  - 开启时 compat 探针（16 列）仍然 0 方块、0 群系不一致。
- 开启后的 GameTest：163/163 通过；关闭（默认）：163/163 通过。`sourceSectionUnloadStopsLightingActiveNeighbor` 偶发失败（一次失败，重跑通过），这是路线中已记录的偶发问题，与本改动无直接关系。
- 限制：只是加载的内存；读取（例如 `/maxy column`）会分配读到的槽位。数据仍在 MaxY 存储中，按访问读入。
- 一个 GameTest（`chunkUnloadDuringPendingRealGenerationCancelsAndClearsPartialState`）通过手动置空槽位模拟“缺失区段”，惰性槽位下这种模拟不再成立，只在关闭模式下检查。
- 固化（2026-11-23）：惰性槽位默认开启（`-PmaxyColumnWindow=false` 关闭）。验证：GameTest 163/163（开启、关闭各一次，开启另跑两次），单元测试 207/207，compat 探针 litho/tb/ru/yung 各 0 方块、0 群系不一致。
- 下一步：游戏内实测（传送、玩家移动、结构、光照、远距离视距）；处理 `ChunkHolder.broadcastChanges` 的读取分配。

**A2 窗口实现已被取代（2026-11-29）**：下面一节的环形窗口（每列一个固定长度的密集窗口）已删除，改为稀疏区段表。原因：一列只有一个窗口，两名玩家在同一列的区段范围合起来超过窗口时会互相挤掉（读到空气、写入丢失、来回卸载装载），这是设计缺陷，不是边界情况。

**稀疏区段表（2026-11-29，当前实现）**：
- 服务端区块（有 MaxY 运行时的 ServerLevel）不再有按高度的数组：`sections` 和 `postProcessing` 长度为 0，区段放在 `SectionTable`（按区段 Y 排序的不可变快照，增删时整体替换，读取方只取一次引用），后处理列表放在按 Y 的映射，`ChunkHolder` 的待广播方块变化放在按 Y 的映射。大小只跟已加载的区段数成正比，任意多名玩家在任意高度的同一列都只是表里多几项。
- 区段下标恢复为原版的 `Y - 最低区段`，下标只是 Y 的名字。入口是 `ColumnSections`（`peek` 只读不分配，`require` 分配，`install`、`release`、`forEach`、`denseSnapshot`）；读一个没有的区段得到空气（方块）或生物群系源（生物群系），不分配。卸载区段会从表里移除。
- 原版直接读 `sections` 字段的位置全部处理：`ChunkAccess`（`getSection`、`getNoiseBiome`、`getHighestFilledSectionIndex`、`findBlocks`、`isYSpaceEmpty`、`isSectionEmpty`、`addPackedPostProcess`）、`LevelChunk`（`getBlockState`、`getFluidState`、`postProcessGeneration`、从 ProtoChunk 升级时搬运）、`ProtoChunk`（读、写空气、后处理）、`ChunkHolder`、`ChunkSerializer`、区块包、`ServerLevel.tickChunk`（已有）、光照初始化（已有）。原版需要整列数组的消费者（PROTOCHUNK 保存、关掉区段网络同步的区块包路径）拿到按需构造的临时数组。
- 窗口、滑动、驱逐、`outsideSection`（写入丢失）全部删除，`ColumnWindow` 和 `ProtoChunkWindowMixin` 已移除。`SectionVerticalWindow.CAP`（默认 64）只剩作为垂直视距上限，不再是存储限制。
- 卸载一列时清理几张按区段的表（`generatedBlockEntities`、`writeProvenance`、`pendingWorldWrites`，延迟写总线的四张表）不再从最低到最高逐个 Y 探测，改查按列的键索引 `ColumnKeyIndex`，工作量跟这一列持有的项数成正比。
- 天空光洞穴层不写死：`SkyLayers`（`com.maxy.api`）按维度类型注册 `[from, to)` 的 Y 范围，范围内未加载区段默认天光 0，其余为 15，默认仍是 64 以下；服务端列天光、`SkyLightDefaultMixin` 和客户端 `SkyEnvironment` 都读它。`computeDarkTop` 从最高的洞穴层往下扫。
- 验证：单元测试通过，GameTest 182/182（新增：区块没有区段数组、只持有用到的区段、同一列相距很远的区段互不影响）。abyss 世界（128 个区段）的真实 walk（视距 14，环 6/8/14，`run/heap/abyss8-*`，PASS，无异常）：`ShortSet[]` 全是长度 0（16 字节），`SectionTable` 数量等于区块列数，`getSections` 的数组长度与世界高度无关。`missingInner` 在 t120 是 9，环形窗口版本是 2048（窗口装不下内圈的区段）。存活堆平台期约 1.47 GB（108 万个区段内容容器，LevelChunk 3350），释放后回落到 1.11 GB（LevelChunk 1898）；环形窗口版本平台期约 1.0–1.2 GB，但那是因为窗口把每列限制在 64 个区段，内圈有 2048 个区段加载不进来，两者不是同一个工作量。每个区段内容容器平均约 1.36 KB，环形版本约 1.96 KB。
- 没做：客户端区块（A5）仍是整列数组；高度图的位宽（A3）随高度取对数，没动；读取方块从数组下标变成二分查找，热路径开销没有基准测试；`SectionRuntime` 里其它随高度的遍历（视图范围内的循环等）未逐个审计。

**（已取代）A2 更正与窗口实现（2026-11-29）**：
- 上面的“固化”不满足 A2 的验收标准（内存随已加载区段数增长，不随高度增长）：惰性槽位的数组长度仍是 `getSectionsCount()`，真实 walk 的堆快照里每个区块约 64 个区段（`ProtoChunk` 与 `ImposterProtoChunk` 全部分配）。`/maxy slots` 的 0/1536 只测了刚加载、没被访问的区块。
- 现在的实现：区块的 `sections`、`postProcessing` 和 `ChunkHolder.changedBlocksPerSection` 的长度是 `min(世界区段数, ColumnWindow.CAP)`（`CAP` 默认 64，`-Dmaxy.windowCap` / `-PmaxyWindowCap`），与世界高度无关。区段的槽位是 Y 对长度取模，窗口滑动时保留的区段槽位不变；窗口外的 Y 的下标是 -1（读到空气，写入丢失）。窗口在区段被激活或写入时滑到该区段，离开窗口的区段先 `dematerialize`。垂直视距半径同步封顶为 `(CAP-2)/2`。`ImposterProtoChunk` 自己的数组长度为 0。
- 依赖“下标顺序 = Y 顺序”的位置已改：`getHighestFilledSectionIndex`、`SectionSkyLightSources`（按 Y 排序的集合）、区块包的线上下标（用维度下标）。
- 验证：CAP=32（64 区段世界上真正使用环）GameTest 182/182，默认 182/182，单元测试通过；CAP=16 有 14 个失败（测试在同一列里同时用相距超过 16 个区段的区段）。真实 walk（视距 14，CAP=32）：区段对象数 442,298 → 179,219，存活堆 1214 → 1056 MB，区块数相同（LevelChunk 3547、ProtoChunk 2884）。
- abyss 世界（高度 2048，128 个区段）的真实 walk（视距 14，窗口 64，PASS，`run/heap/abyss4-*`）：`ChunkHolder` 的变更方块数组平均长度正好 64.0；`ProtoChunk` 的区段数组 64 个（不是 128），`ImposterProtoChunk` 的数组为空；区块数 LevelChunk 628、ProtoChunk 3242 时区段对象 259,013（约 64 个/ProtoChunk）。窗口 64 与 `maxy_tall`（64 个区段）的数组长度一致，和世界高度无关。
- abyss 的 walk 发现并修了三处并发问题（`maxy_tall` 的 64 区段不会滑动窗口，GameTest 碰不到）：离开窗口的槽位置 null，光照线程读到 null；`cover` 里先判断窗口内、再重新算槽位，中间窗口被服务器线程滑走，下标成了 -1；窗口起点不是 volatile。现在离开窗口的槽位换成新的空区段，`cover` 只读一次槽位。
- `computeDarkTop` 改为从 Y=63 的区段往下扫，不再从世界顶部扫。
- 未做：同一列上两个玩家的垂直跨度超过窗口时没有稀疏路径兜底；原版非稀疏的整列区块包路径（关掉区段网络同步时）按槽位顺序写，对环形窗口不正确；`ChunkSerializer` 的后处理按槽位保存，窗口滑动后重新加载可能错位；`SectionSkyLightSources.computeDarkTop` 仍按世界高度循环（CPU，不是数组）。


M1 与 M2/M3 可以并行（文件基本不重叠：M1 在 `SectionRuntime` 的 view/生成调度和网络，M3 在 mixin facade 层）。如果要提前发版，M1 完成后可以先出 `0.2.0`（三圈视距，高度仍 ≤2048）。

## 5. 1.0.0 验收清单

- y = +1,000,000、0、-1,000,000 处：生成、放置/破坏、流体、红石、光照、实体移动/保存/重载均正确；重启后一致。
- 服务端内存与 tick 成本只随已加载区段数增长：同一视距下 y=0 与 y=-1,000,000 的数值同级。
- 内圈盒内区段 100% FULL；外圈只有可视区段被生成；超距离只有地表 + 其上 feature 半径区段被生成；三者无重叠（GameTest 统计每环生成集合）。
- 不同生成顺序（far→outer→inner 与一次性 inner）结果逐方块一致。
- 原版地表范围内与同 seed 原版一致（compat probe 0 mismatch，含 tb/litho/ru/yung 集）。
- Sodium 0.6.13 + Iris 客户端实测：三圈加载、雾、垂直快速移动、极限坐标渲染。
- mod 兼容名单：哪些 mod 因 BlockPos 打包或整列假设不兼容，写进发布说明。

## 6. 主要风险

1. **D0 是不可逆的全局改动**：改了 `BlockPos` 打包，所有维度、所有 mod 都受影响；手写位运算的 mod 会静默出错而不是崩溃 —— 字节码扫描是必须的，不能靠测试撞。
2. **A2 是最大的工作量和兼容风险**：原版和 mod 对“列高度固定”的假设遍布各处；窗口在加载过程中变化（数组重分配）时，持有旧数组引用的代码（Sodium 的 LevelSlice、mod 缓存）可能读到过期数据。
3. **外圈可视性**在开放地形（海面、天空）下退化为“全部”，成本取决于空气快路径能否做到几乎为零。
4. **超距离的服务端内存**：不做“发送后释放”会随半径平方增长。
5. **工期**：上表合计约 16-23 周；M3 的估算最不确定，以 M2 spike 结果重估。
