# MaxY 1.0.0 发布说明:使用须知与 mod 兼容名单

NeoForge 1.21.1。本文只写使用者需要知道的限制与兼容结果;依据与实测记录在 `roadmap-1.0.0.md`。

## 使用前提

- 只支持**新世界**,不迁移旧存档。
- **服务端与客户端都要装 MaxY**,网络编码与原版不同,原版客户端不能连接。
- `BlockPos` 的打包布局被全局改变(x/z 位数 ±1,000,000,y 同样),对所有维度、所有 mod 生效。

## 兼容名单

| mod | 版本 | 结果 |
|---|---|---|
| Sodium | 0.6.13 | 支持。MaxY 对其区段读取、遍历范围、渲染区段建立做了适配(`SodiumSparseMixin`)。 |
| Iris | 1.8.12 | 支持。客户端实测过一个光影包(ComplementaryReimagined r5.7.1):地表、垂直快速移动、±1,000,000 高度与水平角落渲染正常。其他光影包未测。 |
| Lithium | 0.15.4 | 可用,但 5 项功能被固定关闭(`world.inline_block_access`、`entity.collisions`、`ai.non_poi_block_search`、`world.explosions.block_raycast`、`world.raycast`),`lithium.properties` 里写 `true` 也会被忽略;启动时游戏会显示一条加载警告。关闭后碰撞、爆炸、射线等回到原版实现。 |
| C2ME | 0.4.0-alpha.0.124 | **不兼容**。`neoforge.mods.toml` 声明了 `incompatible`,同时装会在加载阶段被拒绝。 |
| Terralith 2.6.2、Tectonic 3.0.28、Lithostitched 1.8.1 | | 已测:同 seed 下原版地表范围内与原版逐方块、逐群系一致(compat probe 0 不一致)。 |
| Biomes O' Plenty 21.1.0.14、TerraBlender 4.1.0.8 | | 同上,已测。 |
| Regions Unexplored 0.6.3、Biolith 3.0.14 | | 同上,已测。 |
| Yung's Api 5.1.9、Better Dungeons / Mineshafts / Strongholds | | 同上,已测。 |

## 一般性提醒

- 兼容性只在上表列出的版本上测过;表外的 mod 未知。
- 凡是**自己对 `BlockPos` 的 long 做移位/掩码**的 mod 会静默出错(不是崩溃)。对上表 mod 及 MaxY 的字节码扫描没有发现这类代码,其他 mod 没有扫过。
- 凡是**假定一个区块的区段数组覆盖整个世界高度**(`ChunkAccess.getSections()` 按 Y 下标)的 mod,在 MaxY 的维度里读到的是稀疏数组,可能抛出 `SectionContractViolationException`。Lithium 即属此类,所以上面关了 5 项功能。
- 测试范围:服务端 Deep 8192 世界的生成与 300 秒视距行走;y=±1,000,000 的物理(放置/破坏、流体、红石、光照、实体、保存重载)。没有测:Lithium 与多人专用服务器的组合。
