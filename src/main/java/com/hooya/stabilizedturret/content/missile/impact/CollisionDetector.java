package com.hooya.stabilizedturret.content.missile.impact;

import com.hooya.stabilizedturret.content.controller.SableMissileFuze;
import dev.ryanhcode.sable.Sable;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.*;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.UUID;

/** Nonblocking nearest-hit swept collision query. */
public final class CollisionDetector {
    public record Impact(Vec3 position, UUID body) {}

    public static boolean canSweepLoaded(ServerLevel level, Vec3 from, Vec3 to) {
        var chunks = level.getChunkSource();
        int minX = net.minecraft.util.Mth.floor(Math.min(from.x, to.x)) >> 4;
        int maxX = net.minecraft.util.Mth.floor(Math.max(from.x, to.x)) >> 4;
        int minZ = net.minecraft.util.Mth.floor(Math.min(from.z, to.z)) >> 4;
        int maxZ = net.minecraft.util.Mth.floor(Math.max(from.z, to.z)) >> 4;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (chunks.getChunkNow(x, z) == null) return false;
            }
        }
        return true;
    }

    public static boolean crossesTarget(Vec3 from, Vec3 to, Vec3 target) {
        return distanceToSegmentSqr(target, from, to) <= 1.0;
    }

    public static Impact sweep(ServerLevel level, Vec3 from, Vec3 to, Vec3 target, double proximityRadius, boolean proximity) {
        if (level == null || from == null || to == null) return null;
        Impact best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        BlockHitResult block = level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, CollisionContext.empty()));
        if (block.getType() != HitResult.Type.MISS) {
            var body = Sable.HELPER.getContaining(level, block.getBlockPos());
            best = new Impact(block.getLocation(), body == null ? null : body.getUniqueId());
            bestDistance = from.distanceToSqr(best.position());
        }
        EntityHitResult hit = ProjectileUtil.getEntityHitResult(level, null, from, to,
                new AABB(from, to).inflate(Math.max(0.0, proximityRadius)), entity -> entity.isAlive() && entity.isPickable());
        if (hit != null && from.distanceToSqr(hit.getLocation()) < bestDistance) {
            best = new Impact(hit.getLocation(), null);
            bestDistance = from.distanceToSqr(best.position());
        }
        var contact = SableMissileFuze.firstBlockContact(level, from, to);
        if (contact != null && from.distanceToSqr(contact.position()) < bestDistance) {
            best = new Impact(contact.position(), contact.subLevelId());
            bestDistance = from.distanceToSqr(best.position());
        }
        if (proximity && target != null && distanceToSegmentSqr(target, from, to) <= proximityRadius * proximityRadius) {
            Vec3 point = closest(target, from, to);
            if (from.distanceToSqr(point) < bestDistance) best = new Impact(point, null);
        }
        return best;
    }
    private static Vec3 closest(Vec3 p,Vec3 a,Vec3 b){Vec3 d=b.subtract(a);double l=d.lengthSqr();return a.add(d.scale(l<1e-12?0:Math.max(0,Math.min(1,p.subtract(a).dot(d)/l))));}
    private static double distanceToSegmentSqr(Vec3 p,Vec3 a,Vec3 b){return p.distanceToSqr(closest(p,a,b));}
    private CollisionDetector(){}
}
