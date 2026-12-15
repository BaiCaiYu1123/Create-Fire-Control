package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.ChunkEvent;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/** Bounded, server-authoritative radar visibility. No chunk loads, tickets or synchronous disk reads. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class RadarVisibility {
    static final int MAX_RAYS_PER_SCAN = 64;
    static final int MAX_WORLD_STEPS = 16_384;
    static final int MAX_CACHE_TARGETS = 4096;
    static final int PENDING_TRACK_TICKS = 12;
    // An in-progress saved-terrain traversal can outlive the short track hold.
    private static final int MAX_TRAVERSAL_TICKS = 48;
    static final int MAX_WORLD_READS = 128;
    static final int MAX_TRACK_READS = 126;
    static final int MAX_PENDING_READS = 128;
    private static final int DISCOVERY_READS = MAX_WORLD_READS / 2;
    private static final int DISCOVERY_TURN_TICKS = 2 * PENDING_TRACK_TICKS;
    private static final RocketTerrainCache.Snapshot MISSING_CHUNK = new RocketTerrainCache.Snapshot(Map.of());
    private static final ExecutorService TERRAIN_DECODER = Executors.newFixedThreadPool(2, task -> {
        Thread thread = new Thread(task, "Radar terrain decoder");
        thread.setDaemon(true); thread.setPriority(Thread.NORM_PRIORITY - 1); return thread;
    });
    private static final Map<ServerLevel, Terrain> WORLDS = new WeakHashMap<>();
    private static final Map<ServerLevel, RadarTerrainIndex> LIVE = new WeakHashMap<>();
    private final Map<UUID, Sample> samples = new LinkedHashMap<>();
    private final Map<UUID, Progress> pending = new LinkedHashMap<>();
    private final Map<UUID, Motion> motion = new LinkedHashMap<>();
    private final UUID scannerId = UUID.randomUUID();
    private int cursor;
    private int trackedCursor;
    private int discoveryCursor;
    private @Nullable UUID discoveryId;
    private long discoveryStarted;

    public record Target(UUID id, Vec3 center, AABB bounds, Set<UUID> members) {}
    public enum Result { CLEAR, BLOCKED, PENDING }
    private record Motion(Vec3 origin, Vec3 center, long tick, Vec3 sourceVelocity, Vec3 targetVelocity) {}
    private record Sample(Vec3 origin, Vec3 center, AABB bounds, Set<UUID> members,
                          long tick, boolean visible, int latency) {
        boolean matches(Vec3 from, Target target, long now, int ttl) {
            return latency == 0 && now >= tick && now - tick < ttl && from.distanceToSqr(origin) < .0625
                    && target.center.distanceToSqr(center) < .0625 && nearBounds(target.bounds, bounds)
                    && members.equals(target.members);
        }
        boolean retain(Vec3 from, Target target, long now) {
            // Allow one measured refresh interval for a slow moving scan. A
            // deferred attempt cannot extend this interval or become a new sample.
            int hold = Math.max(PENDING_TRACK_TICKS, Math.min(24, latency + 4));
            return visible && withinMotion(from, target, now, hold);
        }
        boolean withinMotion(Vec3 from, Target target, long now, int ticks) {
            return now >= tick && now - tick <= ticks
                    && members.equals(target.members) && from.distanceToSqr(origin) <= 128 * 128
                    && target.center.distanceToSqr(center) <= 256 * 256;
        }
    }
    private static boolean nearBounds(AABB a, AABB b) {
        return Math.abs(a.minX - b.minX) <= .0625 && Math.abs(a.minY - b.minY) <= .0625
                && Math.abs(a.minZ - b.minZ) <= .0625 && Math.abs(a.maxX - b.maxX) <= .0625
                && Math.abs(a.maxY - b.maxY) <= .0625 && Math.abs(a.maxZ - b.maxZ) <= .0625;
    }
    private static final class Progress {
        final Sample geometry;
        final Set<UUID> own;
        double fraction;
        Progress(Vec3 from, Target target, Set<UUID> own, long now) {
            geometry = new Sample(from, target.center, target.bounds, target.members, now, false, 0);
            this.own = Set.copyOf(own);
        }
    }

    /** Unknown/budget-limited targets wait for confirmation; round-robin prevents a blocked prefix starving others. */
    public Set<UUID> scan(Level level, Vec3 origin, Set<UUID> own, List<Target> targets) {
        return scan(level, origin, own, targets, Set.of());
    }

    public static Set<UUID> lockPriority(@Nullable UUID locked, @Nullable UUID selected) {
        UUID id = locked != null ? locked : selected;
        return id == null ? Set.of() : Set.of(id);
    }

    @SubscribeEvent
    public static void chunkLoaded(ChunkEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level) chunkChanged(level, event.getChunk().getPos(), true, 0);
    }

    @SubscribeEvent
    public static void chunkUnloaded(ChunkEvent.Unload event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        var chunk = event.getChunk();
        // Copy a conservative scalar before the chunk is released. No world or
        // palette references are retained, even while the save is still queued.
        int top = chunk.getMinBuildHeight() + 16 * (chunk.getHighestFilledSectionIndex() + 1) + 1;
        chunkChanged(level, chunk.getPos(), false, top);
    }

    private static void chunkChanged(ServerLevel level, ChunkPos pos, boolean loaded, int top) {
        level.getServer().execute(() -> {
            LIVE.computeIfAbsent(level, ignored -> new RadarTerrainIndex()).update(pos.x, pos.z, loaded);
            Terrain terrain = WORLDS.get(level);
            if (terrain != null) {
                terrain.invalidate(pos);
                if (!loaded) terrain.remember(pos.x, pos.z, new ColumnSummary(top, terrain.tick));
            }
        });
    }

    /** A launch needs a new complete ray; pending data neither permits launch nor erases its confirmed track. */
    public Result checkNow(Level level, Vec3 origin, Set<UUID> own, Target target) {
        if (!com.hooya.stabilizedturret.config.FireControlSettings.radarRaycastEnabled()) return Result.CLEAR;
        var container = SubLevelContainer.getContainer(level);
        if (!(container.getLevel() instanceof ServerLevel root)) return Result.BLOCKED;
        long now = root.getGameTime();
        Terrain terrain = WORLDS.computeIfAbsent(root, Terrain::new);
        terrain.begin(now, scannerId);
        if (pending.size() >= MAX_CACHE_TARGETS && !pending.containsKey(target.id))
            pending.remove(pending.keySet().iterator().next());
        pending.put(target.id, new Progress(origin, target, own, now));
        evaluate(root, terrain, origin, own, target, now, new HashSet<>(), false);
        if (pending.containsKey(target.id)) return Result.PENDING;
        Sample result = samples.get(target.id);
        return result != null && result.visible ? Result.CLEAR : Result.BLOCKED;
    }

    public boolean isPending(UUID id) { return pending.containsKey(id); }

    public Set<UUID> scan(Level level, Vec3 origin, Set<UUID> own, List<Target> targets, Set<UUID> priorities) {
        if (!com.hooya.stabilizedturret.config.FireControlSettings.radarRaycastEnabled()) {
            // Clear old obstruction results so re-enabling starts with fresh geometry.
            clear();
            Set<UUID> visible = new HashSet<>();
            for (Target target : targets) visible.add(target.id);
            return visible;
        }
        var container = SubLevelContainer.getContainer(level);
        if (!(container.getLevel() instanceof ServerLevel root) || targets.isEmpty()) {
            clear();
            return Set.of();
        }
        Terrain terrain = WORLDS.computeIfAbsent(root, Terrain::new);
        long now = root.getGameTime();
        terrain.begin(now, scannerId);
        int ttl = Math.min(20, Math.max(4, (targets.size() + 31) / 32));
        int count = targets.size(), visited = 0, rays = 0;
        discoveryCursor = Math.floorMod(discoveryCursor, count);
        boolean continueDiscovery = discoveryId != null && now >= discoveryStarted
                && now - discoveryStarted < DISCOVERY_TURN_TICKS;
        Target discovery = null, nextDiscovery = null;
        int nextRank = count, nextIndex = -1, index = 0;
        Set<UUID> present = new ObjectOpenHashSet<>(count);
        Set<UUID> visible = new HashSet<>();
        List<Target> tracked = new ArrayList<>();
        for (Target target : targets) {
            present.add(target.id);
            Sample cached = samples.get(target.id);
            boolean current = cached != null && cached.matches(origin, target, now, ttl);
            if (cached != null && cached.visible && (current || cached.retain(origin, target, now))) {
                visible.add(target.id); tracked.add(target);
            } else if (!current && discovery == null) {
                if (continueDiscovery && target.id.equals(discoveryId)) {
                    discovery = target;
                } else {
                    // Candidate order rotates after each turn. Choose here while we
                    // already have the target's cached sample in hand.
                    int rank = index - discoveryCursor;
                    if (rank < 0) rank += count;
                    if (priorities.contains(target.id)) rank -= count;
                    if (rank < nextRank) {
                        nextDiscovery = target;
                        nextRank = rank;
                        nextIndex = index;
                    }
                }
            }
            index++;
        }
        samples.keySet().retainAll(present);
        pending.keySet().retainAll(present);
        motion.keySet().retainAll(present);
        if (discovery == null) {
            discovery = nextDiscovery;
            discoveryId = discovery == null ? null : discovery.id;
            if (discovery != null) {
                discoveryStarted = now;
                discoveryCursor = (nextIndex + 1) % count;
            }
        }
        // Refresh established tracks before spending the whole slice on new candidates.
        // Rotation and the reserved acquisition slice prevent either group starving the other.
        tracked.sort(Comparator.comparingDouble(target -> target.center.distanceToSqr(origin)));
        if (tracked.size() > 64) tracked = tracked.subList(0, 64);
        Set<UUID> attempted = new HashSet<>();
        // A locked ray still checks first, but its prediction must leave room for an
        // unfinished discovery. Split the existing read budget only under contention.
        if (discovery != null) terrain.readLimit = MAX_WORLD_READS - DISCOVERY_READS;
        if (!priorities.isEmpty()) {
            for (Target target : targets) {
                if (!terrain.hasWork() || rays >= MAX_RAYS_PER_SCAN) break;
                if (target == discovery || !priorities.contains(target.id)) continue;
                Sample cached = samples.get(target.id);
                if (cached != null && cached.matches(origin, target, now, ttl)) continue;
                attempted.add(target.id); rays++;
                evaluate(root, terrain, origin, own, target, now, visible);
            }
        }
        if (discovery != null && terrain.hasWork() && rays < MAX_RAYS_PER_SCAN) {
            terrain.readLimit = tracked.isEmpty() ? MAX_WORLD_READS
                    : Math.min(MAX_WORLD_READS, terrain.reads + DISCOVERY_READS);
            attempted.add(discovery.id); rays++;
            evaluate(root, terrain, origin, own, discovery, now, visible);
            if (!pending.containsKey(discovery.id)) discoveryId = null;
        }
        terrain.readLimit = MAX_WORLD_READS;
        int reserve = terrain.localRemaining / 4;
        if (!tracked.isEmpty()) {
            trackedCursor = Math.floorMod(trackedCursor, tracked.size());
            for (int i = 0; i < tracked.size() && rays < MAX_RAYS_PER_SCAN / 2
                    && terrain.hasWork() && terrain.localRemaining > reserve; i++) {
                Target target = tracked.get(trackedCursor);
                trackedCursor = (trackedCursor + 1) % tracked.size();
                if (attempted.contains(target.id)) continue;
                Sample cached = samples.get(target.id);
                if (cached != null && cached.matches(origin, target, now, ttl)) continue;
                attempted.add(target.id); rays++;
                evaluate(root, terrain, origin, own, target, now, visible);
            }
        }
        cursor = Math.floorMod(cursor, count);
        while (visited < count && rays < MAX_RAYS_PER_SCAN && terrain.hasWork()) {
            Target target = targets.get(cursor);
            cursor = (cursor + 1) % count;
            visited++;
            if (attempted.contains(target.id)) continue;
            Sample cached = samples.get(target.id);
            if (cached != null && cached.matches(origin, target, now, ttl)) continue;
            rays++;
            // Other new rays can use the shared cache. Avoid starting a different
            // batch of reads before there is enough data to finish the current one.
            if (discoveryId != null && !visible.contains(target.id)) terrain.readLimit = terrain.reads;
            evaluate(root, terrain, origin, own, target, now, visible);
            terrain.readLimit = MAX_WORLD_READS;
        }
        return visible;
    }

    private void evaluate(ServerLevel root, Terrain terrain, Vec3 origin, Set<UUID> own,
                          Target target, long now, Set<UUID> visible) {
        evaluate(root, terrain, origin, own, target, now, visible, true);
    }
    private void evaluate(ServerLevel root, Terrain terrain, Vec3 origin, Set<UUID> own,
                          Target target, long now, Set<UUID> visible, boolean predict) {
        Sample confirmed = samples.get(target.id);
        terrain.maintaining = confirmed != null && confirmed.visible && now >= confirmed.tick
                && now - confirmed.tick <= 40 && confirmed.members.equals(target.members);
        Progress progress = pending.get(target.id);
        if (progress == null || !progress.own.equals(own)
                || !(progress.geometry.matches(origin, target, now, Integer.MAX_VALUE)
                || progress.geometry.withinMotion(origin, target, now, MAX_TRAVERSAL_TICKS))) {
            progress = new Progress(origin, target, own, now);
            if (pending.size() >= MAX_CACHE_TARGETS && !pending.containsKey(target.id))
                pending.remove(pending.keySet().iterator().next());
            pending.put(target.id, progress);
        }
        try {
            // Complete the exact captured segment, not a different ray with the old
            // segment's progress. Lateral motion otherwise throws away every finished
            // asynchronous read before that segment ever reaches a visibility result.
            Sample geometry = progress.geometry;
            Target captured = new Target(target.id, geometry.center, geometry.bounds, geometry.members);
            boolean moved = !geometry.matches(origin, target, now, Integer.MAX_VALUE);
            // Live blocks and moving plots always use this scan's endpoints. No part of
            // an earlier ray's saved-terrain cursor is applied to a different segment.
            boolean clear = (!moved || currentGeometryClear(root, terrain, origin, target, own))
                    && clear(root, terrain, geometry.origin, captured, own, progress, !predict || terrain.maintaining, moved);
            pending.remove(target.id);
            if (samples.size() >= MAX_CACHE_TARGETS && !samples.containsKey(target.id))
                samples.remove(samples.keySet().iterator().next());
            // A delayed observation may maintain a track, but never counts as
            // a fresh exact match. Start a new traversal at the next scan.
            Sample result = new Sample(origin, target.center, target.bounds, target.members, now, clear,
                    moved ? (int) Math.max(1, now - geometry.tick) : 0);
            samples.put(target.id, result);
            if (clear && result.retain(origin, target, now)) visible.add(target.id);
            else visible.remove(target.id); // A real obstruction ends a track immediately.
        } catch (Deferred ignored) {
            // A pending query is not a blocked ray. Only already-confirmed, recent tracks coast;
            // a new/unconfirmed target is never promoted, and this does not renew its age.
        }
        if (predict && !pending.containsKey(target.id) && samples.get(target.id).latency == 0)
            prefetchMotion(root, terrain, origin, target, now, confirmed);
    }

    /** Prefetch only: predictions never confirm a contact or authorize a launch. */
    private void prefetchMotion(ServerLevel root, Terrain terrain, Vec3 origin, Target target, long now,
                                @Nullable Sample confirmed) {
        Motion previous = motion.get(target.id);
        if (previous != null && now == previous.tick) return;
        Vec3 sourceVelocity = Vec3.ZERO, targetVelocity = Vec3.ZERO;
        if (previous != null && now > previous.tick && now - previous.tick <= 20
                && origin.distanceToSqr(previous.origin) <= 128 * 128
                && target.center.distanceToSqr(previous.center) <= 256 * 256) {
            sourceVelocity = origin.subtract(previous.origin).scale(1.0 / (now - previous.tick));
            targetVelocity = target.center.subtract(previous.center).scale(1.0 / (now - previous.tick));
        }
        if (motion.size() >= MAX_CACHE_TARGETS && !motion.containsKey(target.id)) motion.remove(motion.keySet().iterator().next());
        motion.put(target.id, new Motion(origin, target.center, now, sourceVelocity, targetVelocity));
        if (confirmed == null || !confirmed.retain(origin, target, now)
                || sourceVelocity.lengthSqr() + targetVelocity.lengthSqr() < .0001) return;
        for (int ahead : new int[]{0, 2}) {
            if (!terrain.hasWork() || !terrain.canRequest()) break;
            Vec3 from = origin.add(sourceVelocity.scale(ahead)), to = target.center.add(targetVelocity.scale(ahead));
            Vec3[] segment = OpticalVisibilityRaycast.crop(from, to, new AABB(-30_000_000,
                    root.getMinBuildHeight(), -30_000_000, 30_000_000, root.getMaxBuildHeight(), 30_000_000));
            if (segment == null) continue;
            Vec3 delta = segment[1].subtract(segment[0]);
            try { prefetch(root, terrain, segment[0], delta, 0, 1e-8 / Math.max(1, delta.length())); }
            catch (Deferred ignored) { break; }
        }
    }

    public void clear() {
        samples.clear(); pending.clear(); motion.clear();
        cursor = trackedCursor = discoveryCursor = 0;
        discoveryId = null;
    }

    private static boolean currentGeometryClear(ServerLevel root, Terrain terrain, Vec3 from, Target target, Set<UUID> own) {
        Vec3 delta = target.center.subtract(from);
        double length = delta.length();
        if (!Double.isFinite(length) || length < 1e-6) return false;
        Vec3 to = target.center.subtract(delta.scale(Math.min(.20, length * .01) / length));
        Vec3[] segment = OpticalVisibilityRaycast.crop(from, to, new AABB(-30_000_000,
                root.getMinBuildHeight(), -30_000_000, 30_000_000, root.getMaxBuildHeight(), 30_000_000));
        return (segment == null || terrainClear(root, terrain, segment[0], segment[1],
                BlockPos.containing(from), null, true, 1)) && plotsClear(root, terrain, from, to, target, own);
    }

    private static boolean clear(ServerLevel root, Terrain terrain, Vec3 from, Target target, Set<UUID> own,
                                 Progress progress, boolean checkAllLiveFirst, boolean moved) {
        Vec3 delta = target.center.subtract(from);
        double length = delta.length();
        if (!Double.isFinite(length) || length < 1e-6) return false;
        Vec3 to = target.center.subtract(delta.scale(Math.min(.20, length * .01) / length));
        BlockPos sourceBlock = BlockPos.containing(from);
        Vec3[] segment = OpticalVisibilityRaycast.crop(from, to, new AABB(-30_000_000,
                root.getMinBuildHeight(), -30_000_000, 30_000_000, root.getMaxBuildHeight(), 30_000_000));
        if (segment != null) {
            // Established tracks and immediate checks must see a fresh loaded wall
            // even beyond a disk gap. A new target cannot be shown while waiting, so
            // only revalidate its completed prefix, then check live and saved data together.
            double checkedLiveThrough = moved || checkAllLiveFirst ? 1 : progress.fraction;
            if (!moved && !terrainClear(root, terrain, segment[0], segment[1], sourceBlock, progress, true, checkedLiveThrough)
                    || !terrainClear(root, terrain, segment[0], segment[1], sourceBlock, progress, false, checkedLiveThrough)) return false;
        }
        return moved || plotsClear(root, terrain, from, to, target, own);
    }

    private static boolean plotsClear(ServerLevel root, Terrain terrain, Vec3 from, Vec3 to,
                                      Target target, Set<UUID> own) {
        // Spatial broad phase first; traverse only the occupied part of each physical plot.
        for (var body : SubLevelContainer.getContainer(root).queryIntersecting(new BoundingBox3d(from, to))) {
            terrain.step();
            if (body == null || body.isRemoved() || own.contains(body.getUniqueId())
                    || target.members.contains(body.getUniqueId())) continue;
            var box = body.getPlot().getBoundingBox();
            if (box.minX() > box.maxX() || box.minY() > box.maxY() || box.minZ() > box.maxZ()) continue;
            var pose = body.logicalPose();
            Vec3[] local = OpticalVisibilityRaycast.crop(pose.transformPositionInverse(from),
                    pose.transformPositionInverse(to), new AABB(box.minX(), box.minY(), box.minZ(),
                            box.maxX() + 1.0, box.maxY() + 1.0, box.maxZ() + 1.0));
            if (local == null) continue;
            BlockGetter blocks = OpticalVisibilityRaycast.loadedView(root, body.getPlot());
            if (blocked(blocks, local[0], local[1], null, terrain)) return false;
        }
        return true;
    }

    /** Walk live and saved terrain separately across an asynchronous gap. */
    private static boolean terrainClear(ServerLevel root, Terrain terrain, Vec3 from, Vec3 to, BlockPos source,
                                        Progress progress, boolean loadedOnly, double checkedLiveThrough) {
        Vec3 delta = to.subtract(from);
        double epsilon = 1e-8 / Math.max(1, delta.length());
        double t = loadedOnly ? 0 : progress.fraction;
        double limit = loadedOnly ? checkedLiveThrough : 1;
        boolean indexed = terrain.live.initialized() || root.getChunkSource().getLoadedChunksCount() == 0;
        double minY = Math.min(from.y, to.y);
        boolean alongX = Math.abs(delta.x) >= Math.abs(delta.z);
        while (t < limit) {
            terrain.step();
            double sample = Math.min(limit, t + epsilon);
            int x = (int) Math.floor(from.x + delta.x * sample) >> 4;
            int y = (int) Math.floor(from.y + delta.y * sample) >> 4;
            int z = (int) Math.floor(from.z + delta.z * sample) >> 4;
            int empty = indexed ? terrain.live.emptyScale(x, z) : 0;
            if (empty != 0) {
                double exit = loadedOnly ? squareExit(from, delta, x, z, empty, limit)
                        : empty < 9 ? 0 : terrain.airExit(from, delta, x, z, minY, limit, empty, alongX);
                if (exit > t) {
                    t = exit;
                    if (!loadedOnly) progress.fraction = t;
                    continue;
                }
            }
            double end = Math.min(limit, Math.min(boundary(from.x, delta.x, x),
                    Math.min(boundary(from.y, delta.y, y), boundary(from.z, delta.z, z))));
            if (end <= t) end = Math.min(limit, t + 1e-7);
            PalettedContainer<BlockState> states;
            try {
                var chunk = empty == 0 ? root.getChunkSource().getChunkNow(x, z) : null;
                if (chunk != null) {
                    if ((!loadedOnly && t < checkedLiveThrough) || y < root.getMinSection() || y >= root.getMaxSection()) states = null;
                    else {
                        terrain.forgetLoaded(x, z);
                        states = chunk.getSection(root.getSectionIndexFromSectionY(y)).getStates();
                    }
                }
                else states = loadedOnly ? null : terrain.savedSection(root, x, y, z,
                        layerMask(from.y + delta.y * t, from.y + delta.y * end, y));
            } catch (Deferred deferred) {
                prefetch(root, terrain, from, delta, end, epsilon);
                throw deferred;
            }
            if (states != null && states.maybeHas(RadarVisibility::potentialBlocker)) {
                BlockGetter view = new BlockGetter() {
                    @Override public BlockState getBlockState(BlockPos pos) {
                        if ((pos.getX() >> 4) != x || (pos.getY() >> 4) != y || (pos.getZ() >> 4) != z
                                || pos.equals(source)) return Blocks.AIR.defaultBlockState();
                        return states.get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
                    }
                    @Override public @Nullable BlockEntity getBlockEntity(BlockPos pos) { return null; }
                    @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
                    @Override public int getHeight() { return root.getHeight(); }
                    @Override public int getMinBuildHeight() { return root.getMinBuildHeight(); }
                };
                if (blocked(view, from.add(delta.scale(t)), from.add(delta.scale(end)), source, terrain)) return false;
            }
            t = end;
            if (!loadedOnly) progress.fraction = t;
        }
        return true;
    }

    private static double squareExit(Vec3 from, Vec3 delta, int x, int z, int scale, double limit) {
        return rectangleExit(from, delta, x, z, scale, scale, limit);
    }

    private static double rectangleExit(Vec3 from, Vec3 delta, int x, int z, int sx, int sz, double limit) {
        double endX = Math.abs(delta.x) < 1e-12 ? Double.POSITIVE_INFINITY
                : ((((x >> (sx - 4)) + (delta.x > 0 ? 1 : 0)) << sx) - from.x) / delta.x;
        double endZ = Math.abs(delta.z) < 1e-12 ? Double.POSITIVE_INFINITY
                : ((((z >> (sz - 4)) + (delta.z > 0 ? 1 : 0)) << sz) - from.z) / delta.z;
        return Math.min(limit, Math.min(endX, endZ));
    }

    /** Cold and established rays share bounded look-ahead; neither waits one chunk at a time. */
    private static void prefetch(ServerLevel root, Terrain terrain, Vec3 from, Vec3 delta, double t, double epsilon) {
        int lookAhead = 256;
        for (int i = 0; i < lookAhead && t < 1 && terrain.hasWork() && terrain.canRequest(); i++) {
            terrain.step();
            double sample = Math.min(1, t + epsilon);
            int x = (int) Math.floor(from.x + delta.x * sample) >> 4;
            int y = (int) Math.floor(from.y + delta.y * sample) >> 4;
            int z = (int) Math.floor(from.z + delta.z * sample) >> 4;
            double exit = terrain.airExit(from, delta, x, z, Math.min(from.y, from.y + delta.y),
                    1, 12, Math.abs(delta.x) >= Math.abs(delta.z));
            if (exit > t) { t = exit; continue; }
            double end = Math.min(1, Math.min(boundary(from.x, delta.x, x),
                    Math.min(boundary(from.y, delta.y, y), boundary(from.z, delta.z, z))));
            try { terrain.section(root, x, y, z, layerMask(from.y + delta.y * t, from.y + delta.y * end, y)); }
            catch (Deferred ignored) {
                // One pending header covers a whole region. Do not spend the
                // look-ahead window repeatedly asking for that same header.
                RegionHeader header = terrain.regions.get(ChunkPos.asLong(x >> 5, z >> 5));
                if (header != null && !header.present.isDone() && header.previous == null)
                    end = squareExit(from, delta, x, z, 9, 1);
            }
            t = end > t ? end : Math.min(1, t + 1e-7);
        }
    }

    private static double boundary(double from, double delta, int section) {
        return Math.abs(delta) < 1e-12 ? Double.POSITIVE_INFINITY
                : (((delta > 0 ? section + 1.0 : section) * 16) - from) / delta;
    }

    /** Conservative block-height mask for this section's ray segment, including both endpoints. */
    private static int layerMask(double from, double to, int section) {
        int min = Math.max(0, Math.min(15, (int) Math.floor(Math.min(from, to)) - section * 16));
        int max = Math.max(0, Math.min(15, (int) Math.floor(Math.max(from, to)) - section * 16));
        return (0xffff << min) & (0xffff >>> (15 - max));
    }

    static boolean potentialBlocker(BlockState state) {
        // Waterlogged solids still block. Liquid geometry of every fluid is ignored.
        return !state.isAir() && !(state.getBlock() instanceof LiquidBlock);
    }

    private static boolean blocked(BlockGetter blocks, Vec3 from, Vec3 to, @Nullable BlockPos source, Terrain terrain) {
        return BlockGetter.traverseBlocks(from, to, blocks, (view, pos) -> {
            terrain.step();
            if (pos.equals(source)) return null;
            BlockState state = view.getBlockState(pos);
            if (!potentialBlocker(state)) return null;
            var shape = state.getCollisionShape(view, pos, CollisionContext.empty());
            return shape.isEmpty() ? null : shape.clip(from, to, pos);
        }, unused -> null) != null;
    }

    /** Shared per dimension; values deliberately do not retain the weak ServerLevel key. */
    private static final class Terrain {
        private final Path regionFolder;
        private final RadarTerrainIndex live;
        private final int minY, height;
        private final Long2ObjectLinkedOpenHashMap<RegionHeader> regions = new Long2ObjectLinkedOpenHashMap<>();
        private final Long2ObjectLinkedOpenHashMap<AirTile> air = new Long2ObjectLinkedOpenHashMap<>();
        private final Long2ObjectLinkedOpenHashMap<Saved> saved = new Long2ObjectLinkedOpenHashMap<>();
        // Compact empty-height summaries survive full-palette eviction. Multiple long rays
        // otherwise thrash the 512-chunk cache even while traversing only empty air.
        private final Long2ObjectLinkedOpenHashMap<ColumnSummary> columns = new Long2ObjectLinkedOpenHashMap<>();
        private final AtomicInteger inFlight = new AtomicInteger();
        private final Map<UUID, Long> scanners = new HashMap<>();
        private long tick = Long.MIN_VALUE;
        private int remaining, localRemaining, reads, trackReads, readLimit;
        private boolean maintaining;

        Terrain(ServerLevel root) {
            live = LIVE.computeIfAbsent(root, ignored -> new RadarTerrainIndex());
            minY = root.getMinBuildHeight();
            height = root.getMaxBuildHeight() - minY;
            this.regionFolder = DimensionType.getStorageFolder(root.dimension(),
                    root.getServer().getWorldPath(LevelResource.ROOT)).resolve("region");
        }

        void begin(long now, UUID scanner) {
            if (tick != now) {
                tick = now; remaining = MAX_WORLD_STEPS; reads = trackReads = 0;
                scanners.values().removeIf(last -> now < last || now - last > 40);
            }
            scanners.put(scanner, now);
            localRemaining = Math.max(1, Math.min(4096, MAX_WORLD_STEPS / scanners.size()));
            readLimit = MAX_WORLD_READS;
        }
        boolean hasWork() { return remaining > 0 && localRemaining > 0; }
        boolean canRequest() {
            return reads < readLimit && inFlight.get() < MAX_PENDING_READS
                    && (!maintaining || trackReads < MAX_TRACK_READS);
        }
        private void trackRequest(CompletableFuture<?> future) {
            reads++;
            if (maintaining) trackReads++;
            inFlight.incrementAndGet();
            future.whenComplete((result, error) -> inFlight.decrementAndGet());
        }

        void invalidate(ChunkPos pos) {
            forgetLoaded(pos.x, pos.z);
            air.remove(ChunkPos.asLong(pos.x >> 8, pos.z >> 8));
            RegionHeader header = regions.get(ChunkPos.asLong(pos.getRegionX(), pos.getRegionZ()));
            // The save can still be queued. Let the storage worker look up this chunk
            // even when the last on-disk header didn't contain it.
            if (header != null) {
                int i = RegionHeader.index(pos.x, pos.z);
                header.unloaded.set(i);
                if (header.unresolved != null) header.unresolved.set(i);
            }
        }

        // Aggregate only confirmed region bounds. A complete row or column
        // allows a 4096 x 512 skip without assuming anything about its neighbours.
        double airExit(Vec3 from, Vec3 delta, int x, int z, double minY, double limit, int empty, boolean alongX) {
            long key = ChunkPos.asLong(x >> 8, z >> 8);
            int rx = x >> 5, rz = z >> 5;
            int col = rx & 7, row = (rz & 7) << 3;
            long bit = 1L << (row + col);
            AirTile tile = air.get(key);
            if (tile != null && (tick < tile.created || tick > tile.until)) {
                air.remove(key);
                tile = null;
            }
            if (tile == null || (tile.known & bit) == 0 || minY <= tile.highest) {
                RegionHeader header = regions.get(ChunkPos.asLong(rx, rz));
                if (header == null || tick < header.requested || tick - header.requested > 100 || !header.above(minY))
                    return 0;
                if (tile == null) {
                    air.put(key, tile = new AirTile(tick));
                    if (air.size() > 512) air.removeFirst();
                }
                tile.known |= bit;
                tile.highest = Math.max(tile.highest, header.highest);
                tile.until = Math.min(tile.until, header.requested + 100);
                return squareExit(from, delta, x, z, 9, limit);
            }
            if (empty == 12) {
                if (tile.known == -1L) return squareExit(from, delta, x, z, 12, limit);
                long strip = alongX ? 0xffL << row : 0x0101010101010101L << col;
                if ((tile.known & strip) == strip)
                    return rectangleExit(from, delta, x, z, alongX ? 12 : 9, alongX ? 9 : 12, limit);
            }
            return squareExit(from, delta, x, z, 9, limit);
        }

        private void remember(int x, int z, ColumnSummary column) {
            RegionHeader header = regions.get(ChunkPos.asLong(x >> 5, z >> 5));
            if (header != null) header.record(x, z, column.top);
            columns.putAndMoveToLast(ChunkPos.asLong(x, z), column);
            if (columns.size() > 8192) columns.removeFirst();
        }

        void forgetLoaded(int x, int z) {
            long key = ChunkPos.asLong(x, z);
            if (!saved.isEmpty()) saved.remove(key);
            if (!columns.isEmpty()) columns.remove(key);
        }
        void step() { if (--remaining < 0 || --localRemaining < 0) throw Deferred.INSTANCE; }
        @Nullable PalettedContainer<BlockState> section(ServerLevel root, int x, int y, int z, int layerMask) {
            if (y < root.getMinSection() || y >= root.getMaxSection()) return null;
            var loaded = root.getChunkSource().getChunkNow(x, z);
            if (loaded != null) {
                // A live chunk can change while its old disk snapshot is still cached.
                // Forget that snapshot so unloading never restores obsolete terrain.
                forgetLoaded(x, z);
                return loaded.getSection(root.getSectionIndexFromSectionY(y)).getStates();
            }
            return savedSection(root, x, y, z, layerMask);
        }
        /** Also used by the scan after it has already checked this column's live chunk. */
        @Nullable PalettedContainer<BlockState> savedSection(ServerLevel root, int x, int y, int z, int layerMask) {
            if (y < root.getMinSection() || y >= root.getMaxSection()) return null;
            long key = ChunkPos.asLong(x, z);
            ColumnSummary column = columns.getAndMoveToLast(key);
            if (column != null) {
                if (tick < column.accessed || tick - column.accessed > 100) columns.remove(key);
                else {
                    column.accessed = tick;
                    if (!column.intersects(y, layerMask)) return null;
                }
            }
            Saved entry = saved.getAndMoveToLast(key);
            if (entry != null && entry.future.isDone() && (tick < entry.accessed || tick - entry.accessed > 100
                    || entry.future.getNow(null) == null && tick - entry.requested > 100
                    || entry.future.getNow(null) == MISSING_CHUNK && tick - entry.requested > 20)) {
                saved.remove(key); entry = null;
            }
            if (entry == null) {
                if (absentFromRegion(x, z)) return null;
                if (!canRequest()) throw Deferred.INSTANCE;
                if (saved.size() >= 512) {
                    var it = saved.values().iterator();
                    while (saved.size() >= 512 && it.hasNext()) if (it.next().future.isDone()) it.remove();
                    if (saved.size() >= 512) throw Deferred.INSTANCE;
                }
                entry = new Saved(tick, root.getChunkSource().chunkMap.read(new ChunkPos(x, z)), minY, height, y);
                trackRequest(entry.future);
                saved.putAndMoveToLast(key, entry);
            }
            // Keep the prefix of an active long ray alive while later chunks are
            // fetched. Expiring by request time can make a moving 4km ray restart forever.
            entry.accessed = tick;
            if (!entry.future.isDone()) throw Deferred.INSTANCE;
            var snapshot = entry.future.getNow(null);
            if (snapshot == null) throw Deferred.INSTANCE;
            if (snapshot == MISSING_CHUNK) return null;
            entry.column.accessed = tick;
            remember(x, z, entry.column);
            if (entry.column.layers == null) {
                // The higher request didn't decode block palettes. An overlapping
                // lower request must read the real shapes, never an empty snapshot.
                saved.remove(key);
                if (entry.column.intersects(y, layerMask)) return savedSection(root, x, y, z, layerMask);
                return null;
            }
            if (!entry.column.intersects(y, layerMask)) return null;
            return snapshot.sections().get(y & 0xff);
        }

        private boolean absentFromRegion(int x, int z) {
            int rx = x >> 5, rz = z >> 5;
            long key = ChunkPos.asLong(rx, rz);
            RegionHeader header = regions.getAndMoveToLast(key);
            int index = RegionHeader.index(x, z);
            if (header != null && header.unloaded.get(index)) return false;
            boolean refresh = header != null && header.present.isDone()
                    && (tick < header.requested || tick - header.requested > 100);
            if (header == null || refresh && canRequest()) {
                if (!canRequest()) throw Deferred.INSTANCE;
                Path path = regionFolder.resolve("r." + rx + "." + rz + ".mca");
                var present = CompletableFuture.supplyAsync(() -> RegionHeader.read(path), TERRAIN_DECODER)
                        .exceptionally(error -> RegionHeader.UNREADABLE);
                trackRequest(present);
                header = new RegionHeader(tick, present, header);
                regions.putAndMoveToLast(key, header);
                if (regions.size() > 512) regions.removeFirst();
            }
            // Routine refreshes reuse the last header. Unloads invalidate individual
            // absences immediately, including when a refresh is already queued.
            BitSet present = header.present.getNow(header.previous);
            if (present == null) throw Deferred.INSTANCE;
            return present != RegionHeader.UNREADABLE && !present.get(index);
        }
    }

    private static final class AirTile {
        final long created;
        long until = Long.MAX_VALUE, known;
        int highest = Integer.MIN_VALUE;
        AirTile(long now) { created = now; }
    }

    private static final class RegionHeader {
        private static final int CHUNKS_PER_REGION = 32 * 32;
        private static final BitSet EMPTY = new BitSet();
        private static final BitSet UNREADABLE = new BitSet();
        final long requested;
        final CompletableFuture<BitSet> present;
        final @Nullable BitSet previous;
        final BitSet unloaded;
        private BitSet unresolved;
        private int highest = Integer.MIN_VALUE;

        RegionHeader(long requested, CompletableFuture<BitSet> present, @Nullable RegionHeader old) {
            this.requested = requested;
            this.present = present;
            this.previous = old == null ? null : old.present.getNow(null);
            this.unloaded = old == null ? new BitSet() : old.unloaded;
        }

        static int index(int x, int z) { return (z & 31) * 32 + (x & 31); }

        private BitSet unresolved() {
            if (unresolved != null) return unresolved;
            BitSet mask = present.getNow(null);
            if (mask == null || mask == UNREADABLE) return null;
            unresolved = (BitSet) mask.clone();
            unresolved.or(unloaded);
            return unresolved;
        }
        void record(int x, int z, int top) {
            BitSet missing = unresolved();
            if (missing == null) return;
            highest = Math.max(highest, top);
            missing.clear(index(x, z));
        }
        boolean above(double y) {
            BitSet missing = unresolved();
            return missing != null && missing.isEmpty() && y > highest;
        }

        /** Read the Anvil location table only. A failed or partial read falls back to chunk storage. */
        static BitSet read(Path path) {
            int bytes = CHUNKS_PER_REGION * Integer.BYTES;
            try (var stream = Files.newInputStream(path)) {
                byte[] header = stream.readNBytes(bytes);
                if (header.length == 0) return EMPTY;
                if (header.length < bytes) return UNREADABLE;
                var offsets = ByteBuffer.wrap(header).asIntBuffer();
                var present = new BitSet(CHUNKS_PER_REGION);
                for (int i = 0; i < CHUNKS_PER_REGION; i++) if (offsets.get(i) != 0) present.set(i);
                return present;
            } catch (NoSuchFileException ignored) {
                return EMPTY;
            } catch (IOException | SecurityException ignored) {
                return UNREADABLE;
            }
        }
    }
    private static final class ColumnSummary {
        final int minSection;
        final int top;
        final short[] layers;
        long accessed;
        ColumnSummary(int top, long now) {
            this.minSection = 0;
            this.top = top;
            this.accessed = now;
            this.layers = null;
        }
        ColumnSummary(RocketTerrainCache.Snapshot snapshot, long now) {
            accessed = now;
            // Saved section Y is a signed byte. Retain just its actual vertical span.
            this.minSection = snapshot.sections().keySet().stream().mapToInt(y -> (byte) (int) y).min().orElse(0);
            int maxSection = snapshot.sections().keySet().stream().mapToInt(y -> (byte) (int) y).max().orElse(-1) + 1;
            layers = new short[maxSection - minSection];
            int highest = Integer.MIN_VALUE;
            for (int y = minSection; y < maxSection; y++) {
                var states = snapshot.sections().get(y & 0xff);
                if (states != null) layers[y - minSection] = (short) solidLayers(states);
                if (layers[y - minSection] != 0) highest = y * 16 + 33 - Integer.numberOfLeadingZeros(layers[y - minSection] & 0xffff);
            }
            top = highest;
        }
        boolean intersects(int y, int mask) {
            if (layers == null) return y * 16 + Integer.numberOfTrailingZeros(mask) < top;
            int index = y - minSection;
            return index >= 0 && index < layers.length && (layers[index] & mask) != 0;
        }
        private static int solidLayers(PalettedContainer<BlockState> states) {
            if (!states.maybeHas(RadarVisibility::potentialBlocker)) return 0;
            if (!states.maybeHas(state -> !potentialBlocker(state))) return 0xffff;
            int mask = 0;
            // Only mixed palettes need inspection, once per decoded snapshot. Usually each
            // occupied height exits at its first block; fluids never mark a blocking layer.
            for (int y = 0; y < 16; y++) {
                plane: for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    if (potentialBlocker(states.get(x, y, z))) { mask |= 1 << y; break plane; }
                }
            }
            return mask;
        }
    }
    private static final class Saved {
        final long requested;
        final CompletableFuture<RocketTerrainCache.Snapshot> future;
        long accessed;
        ColumnSummary column;
        Saved(long requested, CompletableFuture<Optional<CompoundTag>> reader, int minY, int height, int y) {
            this.requested = this.accessed = requested;
            this.future = reader.thenApplyAsync(data -> {
                if (data.isEmpty()) return MISSING_CHUNK;
                CompoundTag tag = data.get();
                int top = surfaceCeiling(tag, minY, height);
                if (y * 16 >= top) {
                    column = new ColumnSummary(top, requested);
                    return ABOVE_SURFACE;
                }
                var snapshot = RocketTerrainCache.decodeSections(tag);
                if (snapshot != null) column = new ColumnSummary(snapshot, requested);
                return snapshot;
            }, TERRAIN_DECODER).exceptionally(error -> null);
        }
        private static final RocketTerrainCache.Snapshot ABOVE_SURFACE = new RocketTerrainCache.Snapshot(Map.of());

        Saved(long requested, CompletableFuture<RocketTerrainCache.Snapshot> future) {
            this.requested = requested; this.accessed = requested;
            // Publish palettes and their immutable occupancy summary together. No palette
            // inspection or waiting for asynchronous work on the simulation thread.
            this.future = future.thenApplyAsync(snapshot -> {
                if (snapshot != null && snapshot != MISSING_CHUNK) column = new ColumnSummary(snapshot, requested);
                return snapshot;
            }, TERRAIN_DECODER).exceptionally(error -> null);
        }
    }
    // WORLD_SURFACE is the first air above all non-air blocks, including fluids.
    // It only proves a miss. Partial generation, inconsistent widths and missing
    // maps must all fall back to real sections. Leave room for tall shapes.
    static int surfaceCeiling(CompoundTag tag, int minY, int height) {
        String status = tag.getString("Status");
        if (height <= 0 || height > 4096 || !(status.equals("minecraft:full") || status.equals("full"))
                || !tag.contains("yPos", 99) || tag.getInt("yPos") != (minY >> 4)) return Integer.MAX_VALUE;
        long[] packed = tag.getCompound("Heightmaps").getLongArray("WORLD_SURFACE");
        int bits = Integer.SIZE - Integer.numberOfLeadingZeros(height);
        int perWord = 64 / bits;
        if (packed.length != (256 + perWord - 1) / perWord) return Integer.MAX_VALUE;
        int highest = 0, mask = (1 << bits) - 1, remaining = 256;
        for (long word : packed) {
            for (int n = Math.min(perWord, remaining); n > 0; n--, word >>>= bits)
                highest = Math.max(highest, (int) word & mask);
            remaining -= perWord;
        }
        return highest <= height ? minY + highest + 1 : Integer.MAX_VALUE;
    }
    private static final class Deferred extends RuntimeException {
        static final Deferred INSTANCE = new Deferred();
        private Deferred() { super(null, null, false, false); }
    }
}
