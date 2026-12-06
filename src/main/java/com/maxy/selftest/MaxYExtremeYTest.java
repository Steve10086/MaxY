package com.maxy.selftest;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.maxy.MaxYMod;
import com.maxy.section.ColumnSections;
import com.maxy.section.SectionRuntime;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Dev: physics at extreme Y. {@code /maxy extremey} builds the same small basin on one column at three heights (near the
 * world's bottom, the surface, near the top) and, after a while of ordinary server ticks, checks that water fell and
 * spread, a redstone line lit a lamp, a piston extended, sand and an item fell and came to rest, and a pig stood on the
 * floor. No player: the chunk is held by a ticket and every section by a view of its own.
 */
@EventBusSubscriber(modid = MaxYMod.MODID)
public final class MaxYExtremeYTest {
    private static final int WAIT_READY_TICKS = 600;
    private static final int RUN_TICKS = 260;

    private static Run run;

    private MaxYExtremeYTest() {
    }

    public static boolean active() {
        return run != null;
    }

    public static int start(CommandSourceStack source, int chunkX, int chunkZ, String mode) {
        if (run != null) {
            say(source, "FAIL already running");
            return 0;
        }
        ServerLevel level = source.getLevel();
        SectionRuntime runtime = SectionRuntime.get(level);
        if (runtime == null) {
            say(source, "FAIL no section runtime");
            return 0;
        }
        run = new Run(source, level, runtime, new ChunkPos(chunkX, chunkZ), mode);
        run.begin();
        return 1;
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post event) {
        Run current = run;
        if (current != null) {
            current.tick();
            if (current.done) {
                run = null;
            }
        }
    }

    private static void say(CommandSourceStack source, String message) {
        MaxYMod.LOGGER.info("EXTREMEY {}", message);
        source.sendSuccess(() -> Component.literal("EXTREMEY " + message), false);
    }

    private static final class Run {
        final CommandSourceStack source;
        final ServerLevel level;
        final SectionRuntime runtime;
        final List<UUID> views = new ArrayList<>();
        int[] bases;
        long startTick;
        long builtTick = -1;
        boolean done;
        final List<net.minecraft.world.entity.Entity> spawned = new ArrayList<>();

        final ChunkPos chunk;
        final int ox;
        final int oz;

        /** "all" builds, runs and checks; "setup" builds and stops a few ticks later; "resume" (after a restart) checks. */
        final String mode;

        Run(CommandSourceStack source, ServerLevel level, SectionRuntime runtime, ChunkPos chunk, String mode) {
            this.mode = mode;
            this.chunk = chunk;
            this.ox = chunk.getMinBlockX();
            this.oz = chunk.getMinBlockZ();
            this.source = source;
            this.level = level;
            this.runtime = runtime;
        }

        void begin() {
            int[] heights = {level.getMinBuildHeight() + 1000, 0, level.getMaxBuildHeight() - 64};
            bases = new int[heights.length];
            for (int i = 0; i < heights.length; i++) {
                bases[i] = Math.floorDiv(heights[i], 16) * 16;
            }
            say(source, "bases " + java.util.Arrays.toString(bases));
            startTick = source.getServer().getTickCount();
            // Radius 2 = ticket level 31: the chunk ticks its blocks and its entities.
            level.getChunkSource().addRegionTicket(TicketType.START, chunk, 2, Unit.INSTANCE);
            level.getChunk(chunk.x, chunk.z);
            for (int base : bases) {
                for (int s = 0; s < 2; s++) {
                    UUID viewId = UUID.randomUUID();
                    views.add(viewId);
                    runtime.updateView(viewId, SectionPos.asLong(chunk.x, (base >> 4) + s, chunk.z), 0);
                }
            }
        }

        void tick() {
            long now = source.getServer().getTickCount();
            if (builtTick < 0) {
                LevelChunk loaded = level.getChunk(chunk.x, chunk.z);
                boolean ready = true;
                for (int base : bases) {
                    ready &= ColumnSections.peek(loaded, base >> 4) != null && ColumnSections.peek(loaded, (base >> 4) + 1) != null;
                }
                if (ready) {
                    if (mode.equals("resume")) {
                        for (int base : bases) {
                            say(source, "resume base " + base + " source=" + level.getBlockState(p(11, base + 20, 8)).getBlock().builtInRegistryHolder().key().location().getPath()
                                    + " air=" + level.getBlockState(p(5, base + 21, 5)).getBlock().builtInRegistryHolder().key().location().getPath()
                                    + " low=" + level.getBlockState(p(5, base + 5, 5)).getBlock().builtInRegistryHolder().key().location().getPath()
                                    + " low[" + stateOf(base >> 4) + "] up[" + stateOf((base >> 4) + 1) + "] installs=" + runtime.knownEmptyInstallCount());
                        }
                    }
                    for (int base : bases) {
                        if (mode.equals("resume")) {
                            net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(ox, base - 2, oz, ox + 16, base + 40, oz + 16);
                            spawned.addAll(level.getEntities((net.minecraft.world.entity.Entity) null, box, e -> true));
                        } else {
                            build(base);
                        }
                    }
                    builtTick = now;
                    say(source, "built after " + (now - startTick) + " ticks");
                } else if (now - startTick > WAIT_READY_TICKS) {
                    finish("FAIL sections not ready after " + WAIT_READY_TICKS + " ticks");
                }
                return;
            }
            if (mode.startsWith("setup")) {
                if (now - builtTick >= (mode.length() > 5 ? Integer.parseInt(mode.substring(5)) : 4)) {
                    // leave everything as it is, scheduled ticks and falling things included, for the restart
                    for (int base : bases) {
                        say(source, "setup before release base " + base + " low[" + stateOf(base >> 4) + "] up[" + stateOf((base >> 4) + 1) + "]");
                    }
                    for (UUID viewId : views) {
                        runtime.removeView(viewId);
                    }
                    level.getChunkSource().removeRegionTicket(TicketType.START, chunk, 2, Unit.INSTANCE);
                    say(source, "setup done, the world is left mid-physics");
                    for (int base : bases) {
                        say(source, "setup after release base " + base + " low[" + stateOf(base >> 4) + "] up[" + stateOf((base >> 4) + 1) + "]");
                    }
                    done = true;
                }
                return;
            }
            if (now - builtTick >= RUN_TICKS) {
                int failed = 0;
                for (int base : bases) {
                    failed += check(base);
                }
                finish((failed == 0 ? "PASS" : "FAIL") + " failed=" + failed);
            }
        }

        /** Debug: what the level holds for one section: its stored data, its live section, its marks. */
        String stateOf(int sectionY) {
            long key = SectionPos.asLong(chunk.x, sectionY, chunk.z);
            com.maxy.section.store.SectionData data = runtime.getStore().get(key);
            LevelChunk loaded = level.getChunk(chunk.x, chunk.z);
            net.minecraft.world.level.chunk.LevelChunkSection live = ColumnSections.peek(loaded, sectionY);
            return "data=" + (data == null ? "none" : (data.getSection() == null ? "noSection" : data.getSection().hasOnlyAir() ? "air" : "blocks")
                    + (data.isDirty() ? "+dirty" : "") + (data.isPersisted() ? "+persisted" : "") + (data.getAccess() != null ? "+access" : ""))
                    + " live=" + (live == null ? "none" : live.hasOnlyAir() ? "air" : "blocks") + " marks=" + markOf(sectionY)
                    + " stage=" + runtime.generatedSectionStage(key) + " holder=" + (runtime.getSectionHolder(key) == null ? "none" : runtime.getSectionHolder(key).getPersistedStatus());
        }

        String markOf(int sectionY) {
            long key = SectionPos.asLong(chunk.x, sectionY, chunk.z);
            synchronized (runtime.deferredWriteBus()) {
                return runtime.deferredWriteBus().marks().completed(key) + "/" + runtime.deferredWriteBus().marks().empty(key);
            }
        }

        BlockPos p(int x, int y, int z) {
            return new BlockPos(ox + x, y, oz + z);
        }

        // Basin x 2..14, z 2..14 above a stone floor at y=base. Wall at x=8 splits it: water (x 9..13) | redstone (x 3..7).
        void build(int base) {
            int flags = 2 | 16;
            for (int x = 2; x <= 14; x++) {
                for (int z = 2; z <= 14; z++) {
                    for (int y = base + 1; y <= base + 24; y++) {
                        level.setBlock(p(x, y, z), Blocks.AIR.defaultBlockState(), flags);
                    }
                    level.setBlock(p(x, base, z), Blocks.STONE.defaultBlockState(), flags);
                    boolean rim = x == 2 || x == 14 || z == 2 || z == 14 || x == 8 || (z == 5 && x >= 9);
                    if (rim) {
                        for (int y = base + 1; y <= base + 3; y++) {
                            level.setBlock(p(x, y, z), Blocks.STONE.defaultBlockState(), flags);
                        }
                    }
                }
            }
            // water: a source twenty above the floor, falls across the section boundary at base+16 and spreads
            level.setBlock(p(11, base + 20, 8), Blocks.WATER.defaultBlockState(), 3);
            // lava: a source two above the floor of its own pen, falls one and spreads
            level.setBlock(p(11, base + 2, 4), Blocks.LAVA.defaultBlockState(), 3);
            // redstone line to a lamp
            level.setBlock(p(4, base + 1, 4), Blocks.REDSTONE_WIRE.defaultBlockState(), 3);
            level.setBlock(p(5, base + 1, 4), Blocks.REDSTONE_WIRE.defaultBlockState(), 3);
            level.setBlock(p(6, base + 1, 4), Blocks.REDSTONE_WIRE.defaultBlockState(), 3);
            level.setBlock(p(7, base + 1, 4), Blocks.REDSTONE_LAMP.defaultBlockState(), 3);
            level.setBlock(p(3, base + 1, 4), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
            // piston facing up, powered by a redstone block beside it
            level.setBlock(p(5, base + 1, 7), Blocks.PISTON.defaultBlockState()
                    .setValue(PistonBaseBlock.FACING, Direction.UP), 3);
            level.setBlock(p(6, base + 1, 7), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
            // sand with air below
            level.setBlock(p(4, base + 20, 11), Blocks.SAND.defaultBlockState(), 3);
            level.scheduleTick(p(4, base + 20, 11), Blocks.SAND, 2);
            // an item and a pig
            ItemEntity item = new ItemEntity(level, ox + 6.5, base + 20, oz + 12.5, new ItemStack(Items.STICK));
            item.setPickUpDelay(32767);
            item.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            level.addFreshEntity(item);
            spawned.add(item);
            Pig pig = EntityType.PIG.create(level);
            pig.moveTo(ox + 5.5, base + 2, oz + 10.5, 0, 0);
            level.addFreshEntity(pig);
            spawned.add(pig);
        }

        int check(int base) {
            int failed = 0;
            StringBuilder report = new StringBuilder("base " + base + ":");
            // water: fell to the floor and spread
            int spread = 0;
            for (int x = 9; x <= 13; x++) {
                for (int z = 6; z <= 13; z++) {
                    if (level.getFluidState(p(x, base + 1, z)).is(net.minecraft.tags.FluidTags.WATER)) {
                        spread++;
                    }
                }
            }
            boolean column = level.getFluidState(p(11, base + 2, 8)).is(net.minecraft.tags.FluidTags.WATER)
                    && level.getFluidState(p(11, base + 17, 8)).is(net.minecraft.tags.FluidTags.WATER);
            boolean water = spread >= 15 && column;
            if (!(level.getFluidState(p(11, base + 2, 8)).is(net.minecraft.tags.FluidTags.WATER)
                    && level.getFluidState(p(11, base + 17, 8)).is(net.minecraft.tags.FluidTags.WATER))
                    || !level.getBlockState(p(4, base + 1, 11)).is(Blocks.SAND)) {
                StringBuilder cells = new StringBuilder(" column[");
                for (int y = base + 1; y <= base + 21; y += 2) {
                    cells.append(level.getFluidState(p(11, y, 8)).isEmpty() ? '.' : level.getFluidState(p(11, y, 8)).isSource() ? 'S' : 'w');
                }
                cells.append("] sand[").append(level.getBlockState(p(4, base + 1, 11)).getBlock().builtInRegistryHolder().key().location().getPath())
                        .append(',').append(level.getBlockState(p(4, base + 20, 11)).getBlock().builtInRegistryHolder().key().location().getPath()).append(']');
                report.append(cells);
            }
            report.append(" water(spread=").append(spread).append(",column=").append(column).append(')').append(water ? "ok" : "BAD");
            // lava spread over its pen
            int lava = 0;
            for (int x = 9; x <= 13; x++) {
                for (int z = 3; z <= 4; z++) {
                    if (level.getFluidState(p(x, base + 1, z)).is(net.minecraft.tags.FluidTags.LAVA)) {
                        lava++;
                    }
                }
            }
            boolean lavaOk = lava >= 3;
            report.append(" lava(").append(lava).append(')').append(lavaOk ? "ok" : "BAD");
            // lamp lit
            net.minecraft.world.level.block.state.BlockState lampState = level.getBlockState(p(7, base + 1, 4));
            boolean lamp = lampState.is(Blocks.REDSTONE_LAMP) && lampState.getValue(RedstoneLampBlock.LIT);
            if (!lampState.is(Blocks.REDSTONE_LAMP)) {
                report.append(" lampPos=").append(lampState.getBlock().builtInRegistryHolder().key().location().getPath())
                        .append(" floor=").append(level.getBlockState(p(7, base, 4)).getBlock().builtInRegistryHolder().key().location().getPath())
                        .append(" wall=").append(level.getBlockState(p(2, base + 1, 2)).getBlock().builtInRegistryHolder().key().location().getPath());
            }
            report.append(" lamp=").append(lamp ? "ok" : "BAD");
            // piston extended with a head above
            boolean piston = level.getBlockState(p(5, base + 1, 7)).is(Blocks.PISTON)
                    && level.getBlockState(p(5, base + 1, 7)).getValue(PistonBaseBlock.EXTENDED)
                    && level.getBlockState(p(5, base + 2, 7)).is(Blocks.PISTON_HEAD);
            report.append(" piston=").append(piston ? "ok" : "BAD");
            // sand landed on the floor
            boolean sand = level.getBlockState(p(4, base + 1, 11)).is(Blocks.SAND)
                    && level.getBlockState(p(4, base + 20, 11)).isAir();
            report.append(" sand=").append(sand ? "ok" : "BAD");
            // item and pig on the floor
            boolean item = false;
            boolean pigOk = false;
            for (net.minecraft.world.entity.Entity entity : spawned) {
                boolean thisBase = Math.abs(entity.getY() - base) < 40 && !entity.isRemoved();
                if (thisBase) {
                    report.append(' ').append(entity instanceof ItemEntity ? "item@" : "pig@").append(String.format("%.2f,%.2f,%.2f", entity.getX(), entity.getY() - base, entity.getZ())).append(entity.onGround() ? "g" : "air");
                }
                if (entity instanceof ItemEntity && thisBase && entity.getY() >= base + 1 && entity.getY() < base + 1.5
                        && entity.onGround()) {
                    item = true;
                }
                // a wandering pig may stand over the piston and be lifted onto its head (base+3)
                if (entity instanceof Pig && thisBase && entity.getY() >= base + 1 && entity.getY() < base + 4.5) {
                    pigOk = true;
                }
            }
            report.append(" item=").append(item ? "ok" : "BAD").append(" pig=").append(pigOk ? "ok" : "BAD");
            if (!(water && lavaOk && lamp && piston && sand && item && pigOk)) {
                failed = 1;
            }
            say(source, report.toString());
            return failed;
        }

        void finish(String message) {
            for (net.minecraft.world.entity.Entity entity : spawned) {
                entity.discard();
            }
            for (UUID viewId : views) {
                runtime.removeView(viewId);
            }
            level.getChunkSource().removeRegionTicket(TicketType.START, chunk, 2, Unit.INSTANCE);
            say(source, message);
            done = true;
        }
    }
}
