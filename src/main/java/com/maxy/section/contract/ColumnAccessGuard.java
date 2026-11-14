package com.maxy.section.contract;

import com.maxy.Config;
import com.maxy.section.SectionRuntime;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Runtime barrier for the dense {@link ChunkAccess#getSections()} array.
 *
 * <p>The static scanner catches known source shapes; this guard catches an actual call at
 * runtime. MaxY-managed columns may only reach the dense array through an explicitly marked
 * {@link VanillaCompat} adapter or through a small, named vanilla construction path. Everything
 * else fails loudly instead of silently scanning a complete column.</p>
 */
public final class ColumnAccessGuard {
    private static final StackWalker WALKER =
            StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private ColumnAccessGuard() {
    }

    public static void checkSectionsArray(ChunkAccess chunk, String operation) {
        if (!(chunk instanceof LevelChunk levelChunk)) {
            return;
        }

        if (!(levelChunk.getLevel() instanceof ServerLevel serverLevel)) {
            return;
        }

        if (!Config.SECTION_LIFECYCLE_ENABLED.get()) {
            return;
        }

        SectionRuntime runtime = SectionRuntime.get(serverLevel);
        if (runtime == null) {
            return;
        }

        StackWalker.StackFrame caller = WALKER.walk(frames -> frames
                .filter(frame -> !ColumnAccessGuard.class.getName().equals(frame.getClassName()))
                .filter(frame -> !"com.maxy.mixin.ChunkAccessMixin".equals(frame.getClassName()))
                .filter(frame -> !"net.minecraft.world.level.chunk.ChunkAccess".equals(frame.getClassName()))
                .findFirst()
                .orElse(null));
        String callerName = caller == null
                ? "unknown"
                : caller.getClassName() + "#" + caller.getMethodName();

        if (caller != null && allowed(caller)) {
            return;
        }

        throw SectionContractViolationException.fullColumnAccess(operation, callerName);
    }

    private static boolean allowed(StackWalker.StackFrame caller) {
        Class<?> declaringClass = caller.getDeclaringClass();
        if (declaringClass.isAnnotationPresent(VanillaCompat.class)) {
            return true;
        }

        String className = caller.getClassName();
        String methodName = caller.getMethodName();

        // LevelChunk's constructor copies the source array once while constructing the live chunk.
        // The source is a ProtoChunk during ordinary loading; this path is retained only for the
        // constructor itself, not as a general-purpose section reader.
        if ("net.minecraft.world.level.chunk.LevelChunk".equals(className)
                && "<init>".equals(methodName)) {
            return true;
        }

        // ImposterProtoChunk is the generation facade; it delegates to its wrapped chunk. P3 owns
        // replacing this remaining column-level generation path.
        return "net.minecraft.world.level.chunk.ImposterProtoChunk".equals(className)
                && "getSections".equals(methodName);
    }
}
