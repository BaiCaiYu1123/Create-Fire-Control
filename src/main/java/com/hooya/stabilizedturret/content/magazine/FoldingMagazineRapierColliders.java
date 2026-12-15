package com.hooya.stabilizedturret.content.magazine;

import dev.ryanhcode.sable.physics.config.block_properties.PhysicsBlockPropertyHelper;
import dev.ryanhcode.sable.physics.impl.rapier.Rapier3D;
import dev.ryanhcode.sable.physics.impl.rapier.collider.RapierVoxelColliderData;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3d;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Per-pipeline native handles for plot cells whose geometry depends on a magazine block entity. */
public final class FoldingMagazineRapierColliders {
    private record Surface(double friction, double volume, double restitution) {
        Surface(BlockState state) {
            this(PhysicsBlockPropertyHelper.getFriction(state), PhysicsBlockPropertyHelper.getVolume(state),
                    PhysicsBlockPropertyHelper.getRestitution(state));
        }
    }

    private static final class Entry {
        final Surface surface;
        final RapierVoxelColliderData[] handles = new RapierVoxelColliderData[2];
        int current;
        VoxelShape shape;
        List<AABB> boxes = List.of();

        Entry(Surface surface) {
            this.surface = surface;
        }
    }

    private final Map<Long, Map<BlockPos, Entry>> sections = new HashMap<>();
    private final Map<Surface, ArrayDeque<RapierVoxelColliderData>> freeHandles = new HashMap<>();

    public RapierVoxelColliderData collider(ServerLevel level, BlockPos pos, BlockState state) {
        VoxelShape shape = state.getCollisionShape(level, pos);
        if (shape.isEmpty()) return null;
        long section = SectionPos.asLong(pos);
        var entries = sections.get(section);
        var entry = entries == null ? null : entries.get(pos);

        var surface = new Surface(state);
        if (entry != null && !surface.equals(entry.surface)) {
            retire(entry);
            entry = null;
        }
        if (entry == null) {
            entry = new Entry(surface);
            sections.computeIfAbsent(section, ignored -> new HashMap<>()).put(pos.immutable(), entry);
        }
        if (entry.shape == shape) return entry.handles[entry.current];
        List<AABB> boxes = shape.toAabbs();
        if (!entry.boxes.equals(boxes)) {
            // Rapier compares encoded IDs when replacing a voxel, so alternate handles on geometry changes.
            entry.current ^= 1;
            var collider = entry.handles[entry.current];
            if (collider == null) {
                var free = freeHandles.get(surface);
                collider = free == null ? null : free.pollFirst();
                if (collider == null) {
                    collider = Rapier3D.createVoxelColliderEntry(surface.friction, surface.volume, surface.restitution,
                            false, null);
                }
                entry.handles[entry.current] = collider;
            }
            collider.clearBoxes();
            var lower = new Vector3d();
            var upper = new Vector3d();
            for (AABB box : boxes) {
                collider.addBox(lower.set(box.minX, box.minY, box.minZ), upper.set(box.maxX, box.maxY, box.maxZ));
            }
            entry.boxes = boxes;
        }
        entry.shape = shape;
        return entry.handles[entry.current];
    }

    public void release(BlockPos pos) {
        long section = SectionPos.asLong(pos);
        var entries = sections.get(section);
        if (entries == null) return;
        var entry = entries.remove(pos);
        if (entry != null) retire(entry);
        if (entries.isEmpty()) sections.remove(section);
    }

    public void releaseSection(int x, int y, int z) {
        var entries = sections.remove(SectionPos.asLong(x, y, z));
        if (entries != null) entries.values().forEach(this::retire);
    }

    private void retire(Entry entry) {
        var free = freeHandles.computeIfAbsent(entry.surface, ignored -> new ArrayDeque<>());
        for (var collider : entry.handles) {
            if (collider != null) free.addLast(collider);
        }
    }
}
