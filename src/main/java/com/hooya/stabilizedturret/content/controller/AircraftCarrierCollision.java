package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.compat.synaxis.SynaxisWeldCompat;
import com.hooya.stabilizedturret.content.iff.IffStructureTopology;
import com.hooya.stabilizedturret.network.AircraftCarrierPayload;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Launch-time snapshot of the bodies on the aircraft that released a weapon. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class AircraftCarrierCollision {
    private static final String CARRIER_TAG = "CreateFireControlLaunchCarrier";

    static Set<UUID> capture(Entity shot, ServerLevel root, BindingRef launcher) {
        Set<UUID> bodies = connectedBodies(root, launcher.subLevelId());
        setBodies(shot, bodies);
        return bodies;
    }

    static Set<UUID> restore(Entity shot, UUID controllerBody) {
        if (!shot.getPersistentData().contains(CARRIER_TAG, Tag.TAG_LIST)) {
            ServerLevel root = MianbaoMissileCompat.getRootServerLevel(shot);
            var data = shot.getPersistentData();
            UUID body = controllerBody;
            if (root != null && data.contains("MianbaoQuadRackSource", Tag.TAG_ANY_NUMERIC)) {
                SubLevel rackBody = Sable.HELPER.getContaining(root, BlockPos.of(data.getLong("MianbaoQuadRackSource")));
                body = rackBody == null ? null : rackBody.getUniqueId();
            }
            setBodies(shot, connectedBodies(root, body));
        }
        return bodies(shot);
    }

    static Set<UUID> connectedBodies(ServerLevel root, UUID launcherBody) {
        if (launcherBody == null) return Set.of();
        if (root == null) return Set.of(launcherBody);
        var welds = SynaxisWeldCompat.weldedAdjacency(root);
        if (welds.isEmpty()) return IffStructureTopology.physicallyConnected(root, launcherBody);
        Set<UUID> bodies = new HashSet<>();
        ArrayDeque<UUID> pending = new ArrayDeque<>();
        pending.add(launcherBody);
        while (!pending.isEmpty()) {
            UUID next = pending.removeFirst();
            if (bodies.contains(next)) continue;
            for (UUID member : IffStructureTopology.physicallyConnected(root, next)) {
                if (bodies.add(member)) pending.addAll(welds.getOrDefault(member, Set.of()));
            }
        }
        return Set.copyOf(bodies);
    }

    public static void setBodies(Entity shot, Set<UUID> bodies) {
        ListTag tag = new ListTag();
        for (UUID id : bodies) tag.add(NbtUtils.createUUID(id));
        shot.getPersistentData().put(CARRIER_TAG, tag);
    }

    public static Set<UUID> bodies(Entity shot) {
        if (!(shot.getPersistentData().get(CARRIER_TAG) instanceof ListTag tag) || tag.isEmpty()) return Set.of();
        Set<UUID> result = new HashSet<>();
        for (Tag entry : tag) {
            if (entry instanceof IntArrayTag uuid && uuid.size() == 4) result.add(NbtUtils.loadUUID(uuid));
        }
        return Set.copyOf(result);
    }

    public static boolean ignoresBlock(Entity shot, BlockPos pos) {
        if (!(shot.getPersistentData().get(CARRIER_TAG) instanceof ListTag tag) || tag.isEmpty()) return false;
        SubLevel body = Sable.HELPER.getContaining(shot.level(), pos);
        return body != null && bodies(shot).contains(body.getUniqueId());
    }

    public static boolean ignoresEntity(Entity candidate, Set<UUID> bodies) {
        if (bodies.isEmpty()) return false;
        SubLevel body = Sable.HELPER.getContaining(candidate);
        if (body != null && bodies.contains(body.getUniqueId())) return true;
        body = Sable.HELPER.getTrackingOrVehicleSubLevel(candidate);
        return body != null && bodies.contains(body.getUniqueId());
    }

    @SubscribeEvent
    public static void onStartTracking(PlayerEvent.StartTracking event) {
        if (!(event.getTarget() instanceof Projectile shot) || !(event.getEntity() instanceof ServerPlayer player)
                || !player.connection.hasChannel(AircraftCarrierPayload.TYPE)) return;
        Set<UUID> bodies = bodies(shot);
        if (!bodies.isEmpty()) PacketDistributor.sendToPlayer(player,
                new AircraftCarrierPayload(shot.getId(), shot.getUUID(), List.copyOf(bodies)));
    }

    private AircraftCarrierCollision() {}
}
