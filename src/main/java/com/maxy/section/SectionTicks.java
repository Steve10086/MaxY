package com.maxy.section;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.LongSupplier;

import com.maxy.MaxYMod;
import com.maxy.section.store.SectionData;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;

public final class SectionTicks {
    private static final Function<Block, String> BLOCK_ID = block -> BuiltInRegistries.BLOCK.getKey(block).toString();
    private static final Function<Fluid, String> FLUID_ID = fluid -> BuiltInRegistries.FLUID.getKey(fluid).toString();

    private SectionTicks() {
    }

    public record CapturedTicks(List<CompoundTag> blockTicks, List<CompoundTag> fluidTicks) {
        public static CapturedTicks empty() {
            return new CapturedTicks(List.of(), List.of());
        }
    }

    /**
     * Captures the requested sections with one scan of each chunk tick container.
     *
     * <p>The returned map always contains every requested section, including empty buckets. Tick
     * data is removed from the chunk exactly once during the scan; callers apply the buckets to
     * their {@code SectionData} without touching the column containers again.</p>
     */
    public static Map<Long, CapturedTicks> captureColumn(
            ServerLevel level,
            LevelChunk chunk,
            LongSet sectionPositions) {
        if (sectionPositions.isEmpty()) {
            return Map.of();
        }

        long gameTime = level.getGameTime();
        Map<Long, List<CompoundTag>> blockBySection = new HashMap<>();
        Map<Long, List<CompoundTag>> fluidBySection = new HashMap<>();

        LevelChunkTicks<Block> blockTicks = blockTicks(chunk);
        if (blockTicks != null) {
            if (blockTicks.count() > 0) {
                blockTicks.removeIf(tick -> {
                    long sectionPos = SectionPos.asLong(tick.pos());
                    if (!sectionPositions.contains(sectionPos)) {
                        return false;
                    }

                    blockBySection
                            .computeIfAbsent(sectionPos, ignored -> new java.util.ArrayList<>())
                            .add(SavedTick.saveTick(tick, BLOCK_ID, gameTime));
                    return true;
                });
            }
        } else {
            MaxYMod.LOGGER.debug(
                    "Skipping block tick capture for {} sections: chunk ticks are not a LevelChunkTicks",
                    sectionPositions.size());
        }

        LevelChunkTicks<Fluid> fluidTicks = fluidTicks(chunk);
        if (fluidTicks != null) {
            if (fluidTicks.count() > 0) {
                fluidTicks.removeIf(tick -> {
                    long sectionPos = SectionPos.asLong(tick.pos());
                    if (!sectionPositions.contains(sectionPos)) {
                        return false;
                    }

                    fluidBySection
                            .computeIfAbsent(sectionPos, ignored -> new java.util.ArrayList<>())
                            .add(SavedTick.saveTick(tick, FLUID_ID, gameTime));
                    return true;
                });
            }
        } else {
            MaxYMod.LOGGER.debug(
                    "Skipping fluid tick capture for {} sections: chunk ticks are not a LevelChunkTicks",
                    sectionPositions.size());
        }

        Map<Long, CapturedTicks> captured = new HashMap<>(sectionPositions.size());
        for (long sectionPos : sectionPositions) {
            List<CompoundTag> blocks = blockBySection.get(sectionPos);
            List<CompoundTag> fluids = fluidBySection.get(sectionPos);
            captured.put(
                    sectionPos,
                    (blocks == null && fluids == null)
                            ? CapturedTicks.empty()
                            : new CapturedTicks(
                                    blocks == null ? List.of() : List.copyOf(blocks),
                                    fluids == null ? List.of() : List.copyOf(fluids)));
        }
        return captured;
    }

    public static void capture(ServerLevel level, LevelChunk chunk, long sectionPos, SectionData data) {
        LevelChunkTicks<Block> blockTicks = blockTicks(chunk);
        LevelChunkTicks<Fluid> fluidTicks = fluidTicks(chunk);
        boolean hasBlockTicks = blockTicks != null && blockTicks.count() > 0;
        boolean hasFluidTicks = fluidTicks != null && fluidTicks.count() > 0;
        if (!hasBlockTicks && !hasFluidTicks) {
            data.setBlockTicks(List.of());
            data.setFluidTicks(List.of());
            return;
        }

        long gameTime = level.getGameTime();
        List<CompoundTag> capturedBlocks = null;
        if (hasBlockTicks) {
            java.util.ArrayList<CompoundTag> list = new java.util.ArrayList<>();
            blockTicks.removeIf(tick -> {
                if (SectionPos.asLong(tick.pos()) != sectionPos) {
                    return false;
                }
                list.add(SavedTick.saveTick(tick, BLOCK_ID, gameTime));
                return true;
            });
            if (!list.isEmpty()) {
                capturedBlocks = List.copyOf(list);
            }
        }

        List<CompoundTag> capturedFluids = null;
        if (hasFluidTicks) {
            java.util.ArrayList<CompoundTag> list = new java.util.ArrayList<>();
            fluidTicks.removeIf(tick -> {
                if (SectionPos.asLong(tick.pos()) != sectionPos) {
                    return false;
                }
                list.add(SavedTick.saveTick(tick, FLUID_ID, gameTime));
                return true;
            });
            if (!list.isEmpty()) {
                capturedFluids = List.copyOf(list);
            }
        }

        data.setBlockTicks(capturedBlocks == null ? List.of() : capturedBlocks);
        data.setFluidTicks(capturedFluids == null ? List.of() : capturedFluids);
    }

    public static void restore(
            ServerLevel level,
            LevelChunk chunk,
            long sectionPos,
            SectionData data,
            LongSupplier subTickOrder) {
        if (!data.hasBlockTicks() && !data.hasFluidTicks()) {
            return;
        }

        long gameTime = level.getGameTime();

        LevelChunkTicks<Block> blockTicks = blockTicks(chunk);
        if (data.hasBlockTicks() && blockTicks != null) {
            List<CompoundTag> pending = List.copyOf(data.getBlockTicks());
            data.clearBlockTicks();
            for (CompoundTag tag : pending) {
                restoreBlockTick(tag, blockTicks, sectionPos, gameTime, subTickOrder);
            }
        } else if (data.hasBlockTicks()) {
            MaxYMod.LOGGER.debug(
                    "Skipping block tick restore at section {}: chunk ticks are not a LevelChunkTicks",
                    SectionPos.of(sectionPos));
        }

        LevelChunkTicks<Fluid> fluidTicks = fluidTicks(chunk);
        if (data.hasFluidTicks() && fluidTicks != null) {
            List<CompoundTag> pending = List.copyOf(data.getFluidTicks());
            data.clearFluidTicks();
            for (CompoundTag tag : pending) {
                restoreFluidTick(tag, fluidTicks, sectionPos, gameTime, subTickOrder);
            }
        } else if (data.hasFluidTicks()) {
            MaxYMod.LOGGER.debug(
                    "Skipping fluid tick restore at section {}: chunk ticks are not a LevelChunkTicks",
                    SectionPos.of(sectionPos));
        }
    }

    private static void restoreBlockTick(
            CompoundTag tag,
            LevelChunkTicks<Block> ticks,
            long sectionPos,
            long gameTime,
            LongSupplier subTickOrder) {
        Optional<SavedTick<Block>> parsed = SavedTick.loadTick(tag, SectionTicks::parseBlock);
        if (parsed.isEmpty()) {
            MaxYMod.LOGGER.debug("Skipping unreadable block tick {} in section {}", tag, SectionPos.of(sectionPos));
            return;
        }

        SavedTick<Block> saved = parsed.get();
        if (SectionPos.asLong(saved.pos()) != sectionPos) {
            MaxYMod.LOGGER.debug(
                    "Skipping block tick outside section {}: {}", SectionPos.of(sectionPos), saved.pos());
            return;
        }

        ScheduledTick<Block> tick = saved.unpack(gameTime, subTickOrder.getAsLong());
        try {
            ticks.schedule(tick);
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.debug(
                    "Failed to restore block tick {} in section {}", saved, SectionPos.of(sectionPos), exception);
        }
    }

    private static void restoreFluidTick(
            CompoundTag tag,
            LevelChunkTicks<Fluid> ticks,
            long sectionPos,
            long gameTime,
            LongSupplier subTickOrder) {
        Optional<SavedTick<Fluid>> parsed = SavedTick.loadTick(tag, SectionTicks::parseFluid);
        if (parsed.isEmpty()) {
            MaxYMod.LOGGER.debug("Skipping unreadable fluid tick {} in section {}", tag, SectionPos.of(sectionPos));
            return;
        }

        SavedTick<Fluid> saved = parsed.get();
        if (SectionPos.asLong(saved.pos()) != sectionPos) {
            MaxYMod.LOGGER.debug(
                    "Skipping fluid tick outside section {}: {}", SectionPos.of(sectionPos), saved.pos());
            return;
        }

        ScheduledTick<Fluid> tick = saved.unpack(gameTime, subTickOrder.getAsLong());
        try {
            ticks.schedule(tick);
        } catch (RuntimeException exception) {
            MaxYMod.LOGGER.debug(
                    "Failed to restore fluid tick {} in section {}", saved, SectionPos.of(sectionPos), exception);
        }
    }

    private static Optional<Block> parseBlock(String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        return key == null ? Optional.empty() : BuiltInRegistries.BLOCK.getOptional(key);
    }

    private static Optional<Fluid> parseFluid(String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        return key == null ? Optional.empty() : BuiltInRegistries.FLUID.getOptional(key);
    }

    @SuppressWarnings("unchecked")
    private static LevelChunkTicks<Block> blockTicks(LevelChunk chunk) {
        return chunk.getBlockTicks() instanceof LevelChunkTicks<?> ticks ? (LevelChunkTicks<Block>) ticks : null;
    }

    @SuppressWarnings("unchecked")
    private static LevelChunkTicks<Fluid> fluidTicks(LevelChunk chunk) {
        return chunk.getFluidTicks() instanceof LevelChunkTicks<?> ticks ? (LevelChunkTicks<Fluid>) ticks : null;
    }
}
