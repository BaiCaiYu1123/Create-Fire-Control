package com.hooya.stabilizedturret.client.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.Shapes;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Optional SeedGen adapter. The generator reuses ColumnSpans on a worker thread.
 * Copy only the longest uninterrupted full-cube interval for recently queried tiles.
 * A collision in either fixed-size table costs a cache miss, never a false hit. */
public final class SeedGenColumns {
    private static volatile SeedGenColumns active;
    private final WeakReference<Object> engine;
    private final AtomicLongArray wanted = new AtomicLongArray(1024);
    private final AtomicReferenceArray<Span> columns = new AtomicReferenceArray<>(65536);
    private volatile long expires;
    private volatile boolean incompatible;
    private volatile boolean populated;
    private volatile Access access;

    record Span(int x, int z, int stride, int bottom, int top) {}

    private SeedGenColumns(Object engine) { this.engine = new WeakReference<>(engine); }

    static SeedGenColumns begin(Object engine) {
        SeedGenColumns cache = active;
        if (cache == null || cache.engine.get() != engine) active = cache = new SeedGenColumns(engine);
        cache.expires = System.nanoTime() + 2_000_000_000L;
        return cache;
    }

    private static int slot(int x, int z, int stride) {
        int hash = x * 0x9e3779b9 ^ z * 0x85ebca6b ^ stride * 0xc2b2ae35;
        return (hash ^ (hash >>> 16)) & 65535;
    }
    private static long tile(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL) ^ Long.MIN_VALUE; }

    void request(int tx, int tz) {
        int index = slot(tx, tz, 1) & 1023;
        long key = tile(tx, tz);
        if (wanted.get(index) != key) wanted.set(index, key);
    }

    Span lookup(int x, int z, int stride) {
        Span span = columns.get(slot(x, z, stride));
        return span != null && span.x == x && span.z == z && span.stride == stride ? span : null;
    }

    boolean hasSamples(long x, long z) {
        if (!populated || incompatible) return false;
        for (int stride = 1; stride <= 16; stride <<= 1)
            if (lookup(((int) x) & -stride, ((int) z) & -stride, stride) != null) return true;
        return false;
    }

    /** Called by the optional writer mixin. Never invoke a world or generator from this hook. */
    public static void capture(Object writer, int x, int z, int stride, Object spans) {
        SeedGenColumns cache = active;
        if (cache == null || cache.incompatible || stride < 1 || stride > 16 || (stride & (stride - 1)) != 0) return;
        int tx = x >> 9, tz = z >> 9;
        if (cache.wanted.get(slot(tx, tz, 1) & 1023) != tile(tx, tz) || System.nanoTime() > cache.expires) return;
        try {
            Object owner = cache.engine.get();
            if (owner == null || OWNER.get(writer.getClass()).invoke(writer) != owner) return;
            Access reader = cache.access;
            if (reader == null) cache.access = reader = new Access(spans.getClass());
            int count = (int) reader.count.invokeExact(spans);
            int low = 0, high = 0, bestLow = 0, bestHigh = 0;
            for (int i = 0; i < count; i++) {
                BlockState state = (BlockState) reader.state.invokeExact(spans, i);
                if (state.isAir() || state.getBlock() instanceof LiquidBlock || state.getBlock().hasDynamicShape()
                        || state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) != Shapes.block()) continue;
                int bottom = (int) reader.bottom.invokeExact(spans, i);
                int top = (int) reader.top.invokeExact(spans, i);
                if (bottom != high) low = bottom;
                high = top;
                if (high - low > bestHigh - bestLow) { bestLow = low; bestHigh = high; }
            }
            cache.columns.set(slot(x, z, stride), new Span(x, z, stride, bestLow, bestHigh));
            if (!cache.populated) cache.populated = true;
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            cache.incompatible = true; // Never disrupt the optional mod's terrain generation.
        }
    }

    private static final ClassValue<MethodHandle> OWNER = new ClassValue<>() {
        @Override protected MethodHandle computeValue(Class<?> type) {
            try {
                var field = type.getDeclaredField("engine");
                field.setAccessible(true);
                return MethodHandles.lookup().unreflectGetter(field);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException(error);
            }
        }
    };

    private static final class Access {
        final MethodHandle count, state, bottom, top;
        Access(Class<?> type) throws ReflectiveOperationException {
            var lookup = MethodHandles.lookup();
            count = lookup.unreflect(type.getMethod("count")).asType(MethodType.methodType(int.class, Object.class));
            state = lookup.unreflect(type.getMethod("state", int.class)).asType(MethodType.methodType(BlockState.class, Object.class, int.class));
            MethodType index = MethodType.methodType(int.class, Object.class, int.class);
            bottom = lookup.unreflect(type.getMethod("bottom", int.class)).asType(index);
            top = lookup.unreflect(type.getMethod("top", int.class)).asType(index);
        }
    }
}
