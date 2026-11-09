package com.maxy.section;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.LongSupplier;

import com.maxy.MaxYMod;
import com.maxy.section.store.SectionData;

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

    public static void capture(ServerLevel level, LevelChunk chunk, long sectionPos, SectionData data) {
        long gameTime = level.getGameTime();

        LevelChunkTicks<Block> blockTicks = blockTicks(chunk);
        if (blockTicks != null) {
            List<CompoundTag> captured = blockTicks.getAll()
                    .filter(tick -> SectionPos.asLong(tick.pos()) == sectionPos)
                    .map(tick -> SavedTick.saveTick(tick, BLOCK_ID, gameTime))
                    .toList();
            data.setBlockTicks(captured);
            blockTicks.removeIf(tick -> SectionPos.asLong(tick.pos()) == sectionPos);
        } else {
            MaxYMod.LOGGER.debug(
                    "Skipping block tick capture at section {}: chunk ticks are not a LevelChunkTicks",
                    SectionPos.of(sectionPos));
        }

        LevelChunkTicks<Fluid> fluidTicks = fluidTicks(chunk);
        if (fluidTicks != null) {
            List<CompoundTag> captured = fluidTicks.getAll()
                    .filter(tick -> SectionPos.asLong(tick.pos()) == sectionPos)
                    .map(tick -> SavedTick.saveTick(tick, FLUID_ID, gameTime))
                    .toList();
            data.setFluidTicks(captured);
            fluidTicks.removeIf(tick -> SectionPos.asLong(tick.pos()) == sectionPos);
        } else {
            MaxYMod.LOGGER.debug(
                    "Skipping fluid tick capture at section {}: chunk ticks are not a LevelChunkTicks",
                    SectionPos.of(sectionPos));
        }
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
