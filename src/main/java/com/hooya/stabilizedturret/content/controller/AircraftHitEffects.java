package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.config.AircraftHitEffectConfig;
import com.hooya.stabilizedturret.config.FireControlSettings;
import com.hooya.stabilizedturret.network.AircraftHitEffectPayload;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class AircraftHitEffects {
    private static final String SENT_TAG = "CreateFireControlAircraftHitEffect";
    private static final double VIEW_DISTANCE_SQR =
            AircraftHitEffectPayload.MAX_VIEW_DISTANCE * AircraftHitEffectPayload.MAX_VIEW_DISTANCE;
    private static final int MAX_TRACKS_PER_LEVEL = 64;
    private static final Map<ServerLevel, LinkedHashMap<UUID, Track>> TRACKS = new LinkedHashMap<>();
    private static final Set<String> NATIVE_MISSILES = Set.of(
            "antitankmissile_3tanshe", "antitankmissile_4tanshe", "laserguidedmissiletanshe",
            "lasermissilelaunchertanshe", "portableantiairsystemmissiletanshe", "portableantimissilemissiletanshe",
            "ciws_missiletanshe", "missileturret_missiletanshe");

    private static final class Track {
        final AircraftHitEffectPayload start;
        final long startedAt;
        final long expiresAt;
        final List<ServerPlayer> viewers;
        Vec3 lastCenter;

        Track(AircraftHitEffectPayload start, long startedAt, long expiresAt, List<ServerPlayer> viewers) {
            this.start = start;
            this.startedAt = startedAt;
            this.expiresAt = expiresAt;
            this.viewers = viewers;
            lastCenter = start.worldCenter();
        }
    }

    public static boolean supportsMissile(Entity missile) {
        if (missile == null) return false;
        if (MianbaoAirDefenseCompat.isAnyFireControlMissile(missile)) return !MianbaoRocketPodCompat.isRocket(missile);
        var id = BuiltInRegistries.ENTITY_TYPE.getKey(missile.getType());
        return id.getNamespace().equals("mianbaos_modernwarfare") && NATIVE_MISSILES.contains(id.getPath());
    }

    public static UUID targetBody(Entity missile, HitResult hit) {
        if (!FireControlSettings.airToAirHitEffectEnabled() || !supportsMissile(missile)) return null;
        if (hit instanceof SableMissileFuze.StructureHit structure) return structure.subLevelId();
        if (!(hit instanceof BlockHitResult block) || hit.getType() != HitResult.Type.BLOCK) return null;
        SubLevel body = Sable.HELPER.getContaining(missile.level(), block.getBlockPos());
        return body == null || body.isRemoved() ? null : body.getUniqueId();
    }

    /** The structure and its equipment are live only until the warhead runs. */
    public static void beforeExplosion(ServerLevel level, Entity missile, UUID hitBody) {
        if (hitBody == null || !supportsMissile(missile) || missile.getPersistentData().getBoolean(SENT_TAG)) return;
        if (beforeExplosion(level, hitBody)) missile.getPersistentData().putBoolean(SENT_TAG, true);
    }

    public static boolean beforeExplosion(ServerLevel level, UUID hitBody) {
        if (level == null || hitBody == null || !FireControlSettings.airToAirHitEffectEnabled()) return false;
        var container = SubLevelContainer.getContainer(level);
        SubLevel struck = container.getSubLevel(hitBody);
        if (struck == null || struck.isRemoved()) return false;
        var members = AircraftCarrierCollision.connectedBodies(level, hitBody);
        SubLevel anchor = hasBoundRadar(struck) ? struck : null;
        if (anchor == null) {
            for (UUID member : members) {
                if (member.equals(hitBody) || anchor != null && member.compareTo(anchor.getUniqueId()) >= 0) continue;
                SubLevel part = container.getSubLevel(member);
                if (part != null && !part.isRemoved() && hasBoundRadar(part)) anchor = part;
            }
        }
        if (anchor == null) return false;

        AABB bounds = null;
        for (UUID member : members) {
            SubLevel part = container.getSubLevel(member);
            if (part == null || part.isRemoved()) continue;
            var plot = part.getPlot().getBoundingBox();
            if (plot.minX() > plot.maxX() || plot.minY() > plot.maxY() || plot.minZ() > plot.maxZ()) continue;
            AABB partBounds = StabilizerControllerBlockEntity.subLevelWorldBounds(part);
            if (!Double.isFinite(partBounds.getXsize() + partBounds.getYsize() + partBounds.getZsize())) continue;
            bounds = bounds == null ? partBounds : bounds.minmax(partBounds);
        }
        if (bounds == null) return false;
        Vec3 center = bounds.getCenter();
        Vector3d local = anchor.logicalPose().transformPositionInverse(new Vector3d(center.x, center.y, center.z));
        if (!local.isFinite()) return false;
        float scale = visualScale(bounds);
        var payload = new AircraftHitEffectPayload(level.dimension().location(), anchor.getUniqueId(),
                new Vec3(local.x, local.y, local.z), center, scale);
        List<ServerPlayer> viewers = new ArrayList<>();
        for (var player : level.getServer().getPlayerList().getPlayers()) {
            if (MianbaoMissileCompat.getRootServerLevel(player) != level
                    || !player.connection.hasChannel(AircraftHitEffectPayload.TYPE)) continue;
            boolean supportsMotion = player.connection.hasChannel(AircraftHitEffectPayload.Motion.TYPE);
            if (MianbaoMissileCompat.getWorldPosition(player).distanceToSqr(center)
                    > (supportsMotion ? VIEW_DISTANCE_SQR : 512.0 * 512.0)) continue;
            PacketDistributor.sendToPlayer(player, payload);
            if (supportsMotion) viewers.add(player);
        }
        if (!viewers.isEmpty()) {
            var tracks = TRACKS.computeIfAbsent(level, ignored -> new LinkedHashMap<>());
            Track previous = tracks.remove(payload.body());
            long now = level.getGameTime();
            // Clients can choose different emission lengths, so motion covers the allowed range.
            long expiresAt = now + AircraftHitEffectConfig.MAX_EMISSION_TICKS;
            if (previous != null && previous.expiresAt > now) {
                for (var viewer : previous.viewers) if (!viewers.contains(viewer)) viewers.add(viewer);
            }
            if (tracks.size() >= MAX_TRACKS_PER_LEVEL) tracks.pollFirstEntry();
            tracks.put(payload.body(), new Track(payload, now, expiresAt, viewers));
        }
        return true;
    }

    @SubscribeEvent
    public static void tick(ServerTickEvent.Post event) {
        if (TRACKS.isEmpty()) return;
        TRACKS.entrySet().removeIf(entry -> {
            ServerLevel level = entry.getKey();
            long now = level.getGameTime();
            var container = SubLevelContainer.getContainer(level);
            entry.getValue().entrySet().removeIf(tracked -> {
                Track track = tracked.getValue();
                long age = now - track.startedAt;
                if (now >= track.expiresAt) return true;
                if (age <= 0 || age % AircraftHitEffectPayload.MOTION_INTERVAL != 0) return false;
                track.viewers.removeIf(player -> player.isRemoved()
                        || MianbaoMissileCompat.getRootServerLevel(player) != level);
                if (track.viewers.isEmpty()) return true;
                SubLevel body = container.getSubLevel(tracked.getKey());
                if (body == null || body.isRemoved()) return true;
                Vec3 local = track.start.localCenter();
                Vector3d world = body.logicalPose().transformPosition(new Vector3d(local.x, local.y, local.z));
                if (!world.isFinite()) return false;
                Vec3 center = new Vec3(world.x, world.y, world.z);
                if (center.distanceToSqr(track.lastCenter) < 1.0e-6) return false;
                track.lastCenter = center;
                var payload = new AircraftHitEffectPayload.Motion(track.start.dimension(), tracked.getKey(), center);
                for (var player : track.viewers) {
                    if (MianbaoMissileCompat.getWorldPosition(player).distanceToSqr(center) <= VIEW_DISTANCE_SQR) {
                        PacketDistributor.sendToPlayer(player, payload);
                    }
                }
                return false;
            });
            return entry.getValue().isEmpty();
        });
    }

    @SubscribeEvent
    public static void onStop(ServerStoppingEvent event) { TRACKS.clear(); }

    private static boolean hasBoundRadar(SubLevel body) {
        for (var actor : body.getPlot().getBlockEntityActors()) {
            if (actor instanceof StabilizerControllerBlockEntity controller
                    && !controller.isRemoved() && controller.isAircraftRadarActive()) return true;
        }
        return false;
    }

    static float visualScale(AABB bounds) {
        double size = Math.cbrt(bounds.getXsize() * bounds.getYsize() * bounds.getZsize());
        return (float) Mth.clamp(size / 6.0, 0.65, 5.0);
    }

    private AircraftHitEffects() {}
}
