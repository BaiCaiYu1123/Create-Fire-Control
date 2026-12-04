package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.content.iff.FireControlMissileOwnership;
import com.hooya.stabilizedturret.content.missile.MissileManager;
import com.hooya.stabilizedturret.content.missile.VirtualMissile;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** Live missile behind a radar contact, including shots with no vanilla entity. */
record RadarMissileTarget(@Nullable Entity entity, @Nullable VirtualMissile virtual) {
    static @Nullable RadarMissileTarget find(ServerLevel root, UUID id) {
        Entity entity = findEntity(root, id);
        if (isRadarMissile(entity)) return new RadarMissileTarget(entity, null);
        return findVirtual(root, id);
    }

    static @Nullable RadarMissileTarget findVirtual(ServerLevel root, UUID id) {
        VirtualMissile virtual = MissileManager.find(root, id);
        return virtual == null || virtual.phase() == VirtualMissile.Phase.DEAD
                || virtual.phase() == VirtualMissile.Phase.IMPACT ? null : new RadarMissileTarget(null, virtual);
    }

    static boolean isRadarMissile(@Nullable Entity entity) {
        return entity != null && entity.isAlive() && (FireControlMissileOwnership.isManaged(entity)
                || MianbaoCruiseMissileCompat.isRadarMissile(entity) || MianbaoAircraftCompat.isAirToGroundMissile(entity));
    }

    static @Nullable Entity findEntity(ServerLevel root, UUID id) {
        Entity entity = MathematicalMissileManager.find(root, id);
        if (entity != null) return entity;
        entity = root.getEntity(id);
        if (entity != null) return entity;
        for (var subLevel : SubLevelContainer.getContainer(root).getAllSubLevels()) {
            if (!subLevel.isRemoved() && subLevel.getLevel() instanceof ServerLevel source && source != root) {
                entity = source.getEntity(id);
                if (entity != null) return entity;
            }
        }
        return RwrManagedMissiles.missiles(root).stream()
                .filter(missile -> missile.getUUID().equals(id)).findFirst().orElse(null);
    }

    AABB bounds() {
        return entity == null ? new AABB(virtual.position(), virtual.position()) : worldBounds(entity);
    }

    static AABB worldBounds(Entity entity) {
        AABB local = entity.getBoundingBox();
        if (MathematicalMissileManager.contains(entity)) return local;
        AABB projected = null;
        for (int corner = 0; corner < 8; corner++) {
            Vec3 point = MianbaoMissileCompat.getWorldPosition(entity, new Vec3(
                    (corner & 1) == 0 ? local.minX : local.maxX,
                    (corner & 2) == 0 ? local.minY : local.maxY,
                    (corner & 4) == 0 ? local.minZ : local.maxZ));
            AABB sample = new AABB(point, point);
            projected = projected == null ? sample : projected.minmax(sample);
        }
        return projected;
    }

    void discard(ServerLevel root) {
        if (entity == null) MissileManager.cancel(root, virtual.id());
        else {
            entity.getPersistentData().putBoolean("CreateFireControlIntercepted", true);
            discardFlight(entity);
        }
    }

    static void discardFlight(Entity entity) {
        if (!MathematicalMissileManager.contains(entity)) MianbaoMissileRemoteSync.remove(entity);
        entity.discard();
    }
}
