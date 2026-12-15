package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.mixin.MathematicalMissileEntityAccess;
import com.hooya.stabilizedturret.network.CountermeasureSalvoPayload;
import dev.ryanhcode.sable.Sable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Detached projectile adapters share the missile world-space flight convention. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class MianbaoCountermeasureManager {
    private static final double RADAR_MAX_TARGET_RADIAL_SPEED = 30.0;
    private static final double CHAFF_DECOY_CHANCE = 0.20;
    private static final double FLARE_DECOY_CHANCE = 0.10;
    private static final int CHAFF_LIFETIME_TICKS = 45;
    private static final int REMOTE_SYNC_INTERVAL_TICKS = 4;
    private static final String LAUNCHER_MOUNT = "MianbaoCountermeasureMount";
    private static final ThreadLocal<LaunchScope> ACTIVE_LAUNCH = new ThreadLocal<>();
    private static final Map<UUID, Flight> TRACKED = new LinkedHashMap<>();
    private static final Map<ServerLevel, List<UUID>> REMOVED = new IdentityHashMap<>();
    private static final List<TrackedFlare> RELEASED = new ArrayList<>();

    static LaunchScope expectLaunch(Set<UUID> carrierIds) {
        LaunchScope scope = new LaunchScope(ACTIVE_LAUNCH.get(), carrierIds);
        ACTIVE_LAUNCH.set(scope);
        return scope;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onJoin(EntityJoinLevelEvent event) {
        Entity flare = event.getEntity();
        if (!(event.getLevel() instanceof ServerLevel) || !MianbaoCountermeasureCompat.isCountermeasure(flare)) return;
        LaunchScope launch = ACTIVE_LAUNCH.get();
        var data = flare.getPersistentData();
        var carrier = data.contains(LAUNCHER_MOUNT)
                ? Sable.HELPER.getContaining(flare.level(), BlockPos.of(data.getLong(LAUNCHER_MOUNT)))
                : Sable.HELPER.getContaining(flare);
        Set<UUID> carrierIds = launch != null ? launch.carrierIds
                : MianbaoCountermeasureCompat.connectedCarrierIds(flare.level(), carrier);
        if (registerLaunched(flare, carrierIds, !event.loadedFromDisk())) {
            if (launch != null) launch.captured = flare;
            event.setCanceled(true);
        }
    }

    static boolean registerLaunched(Entity flare, Set<UUID> carrierIds) {
        return registerLaunched(flare, carrierIds, true);
    }

    private static boolean registerLaunched(Entity flare, Set<UUID> carrierIds, boolean checkDecoy) {
        if (!MianbaoCountermeasureCompat.isCountermeasure(flare)) return false;
        ServerLevel level = MianbaoMissileCompat.getRootServerLevel(flare);
        if (level == null) return false;
        return register(flare, level, MianbaoMissileCompat.getWorldPosition(flare),
                MianbaoMissileCompat.getWorldVelocity(flare), carrierIds, false, checkDecoy);
    }

    static boolean registerLauncherFlare(Entity flare, ServerLevel level, Vec3 position,
                                         Vec3 velocity, Set<UUID> carrierIds) {
        LaunchScope launch = ACTIVE_LAUNCH.get();
        if (!register(flare, level, position, velocity, launch == null ? carrierIds : launch.carrierIds,
                false, true)) return false;
        if (launch != null) launch.captured = flare;
        return true;
    }

    static boolean register(Entity adapter, ServerLevel level, Vec3 position, Vec3 velocity,
                            Set<UUID> carrierIds, boolean chaff, boolean checkDecoy) {
        if (!finite(position) || !finite(velocity)) return false;
        if (isTracked(adapter)) return true;
        adapter.getPersistentData().putBoolean(MianbaoCountermeasureCompat.TRACKED_TAG, true);
        ((MathematicalMissileEntityAccess) adapter).createFireControl$setAdapterLevel(level);
        adapter.setPos(position.x, position.y, position.z);
        adapter.setDeltaMovement(velocity);
        adapter.setNoGravity(true);
        int lifetime = chaff ? CHAFF_LIFETIME_TICKS : MianbaoCountermeasureCompat.LIFETIME_TICKS;
        long previousAge = Math.clamp((long) adapter.getPersistentData().getDouble("time"), 0L, lifetime);
        TRACKED.put(adapter.getUUID(), new Flight(adapter, level, Set.copyOf(carrierIds), chaff, level.getGameTime() - previousAge));
        if (checkDecoy && previousAge == 0 && !carrierIds.isEmpty()) {
            RELEASED.add(new TrackedFlare(adapter, carrierIds, chaff));
        }
        return true;
    }

    static boolean isTracked(Entity countermeasure) {
        Flight flight = TRACKED.get(countermeasure.getUUID());
        return flight != null && flight.adapter == countermeasure;
    }

    public static boolean isTrackedId(UUID id) {
        return TRACKED.containsKey(id);
    }

    static List<TrackedFlare> snapshotTracked() {
        return TRACKED.values().stream()
                .map(flight -> new TrackedFlare(flight.adapter, flight.carrierIds, flight.chaff))
                .toList();
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        if (TRACKED.isEmpty() && REMOVED.isEmpty()) return;
        var radars = RELEASED.stream().anyMatch(TrackedFlare::chaff)
                ? ControllerTracker.loadedControllers().stream()
                        .filter(controller -> !controller.isRemoved() && controller.getLevel() != null
                                && !controller.getLevel().isClientSide && controller.isRadarActive())
                        .toList()
                : List.<StabilizerControllerBlockEntity>of();
        for (TrackedFlare release : RELEASED) {
            MianbaoAircraftGuidanceHandler.tryCountermeasureDecoy(release);
            if (release.chaff()) {
                MianbaoAirDefenseGuidanceHandler.tryCountermeasureDecoy(release);
                for (var radar : radars) {
                    var level = radar.getLevel();
                    if (level.getServer() == event.getServer() && level.dimension().equals(release.entity().level().dimension())) {
                        radar.tryChaffInterference(release.carrierIds(), release::succeeds);
                    }
                }
            }
        }
        RELEASED.clear();

        var iterator = TRACKED.values().iterator();
        while (iterator.hasNext()) {
            Flight flight = iterator.next();
            Entity adapter = flight.adapter;
            long age = flight.level.getGameTime() - flight.launchedAt;
            if (adapter.isRemoved() || age >= (flight.chaff ? CHAFF_LIFETIME_TICKS : MianbaoCountermeasureCompat.LIFETIME_TICKS)) {
                REMOVED.computeIfAbsent(flight.level, ignored -> new ArrayList<>()).add(adapter.getUUID());
                iterator.remove();
                adapter.discard();
                continue;
            }
            if (age == 0) continue;
            adapter.setOldPosAndRot();
            adapter.tickCount++;
            Vec3 velocity = adapter.getDeltaMovement();
            Vec3 position = adapter.position();
            Vec3 next = position.add(velocity);
            if (!flight.chaff && MathematicalMissileManager.countermeasureHitsTerrain(flight.level, position, next)) {
                adapter.discard();
                continue;
            }
            adapter.setPos(next.x, next.y, next.z);
            adapter.setDeltaMovement(advanceVelocity(velocity, flight.chaff));
        }
        for (ServerLevel level : event.getServer().getAllLevels()) sync(level);
    }

    static List<CountermeasureSalvoPayload.State> collectUpdates(ServerLevel level, long now) {
        List<CountermeasureSalvoPayload.State> states = new ArrayList<>();
        for (Flight state : TRACKED.values()) {
            Entity entity = state.adapter;
            if (state.level != level || entity.isRemoved() || !entity.isAlive()
                    || !state.unsent && now % REMOTE_SYNC_INTERVAL_TICKS != 0) continue;
            states.add(new CountermeasureSalvoPayload.State(entity.getUUID(), entity.position(),
                    entity.getDeltaMovement(), state.chaff));
            state.unsent = false;
        }
        return states;
    }

    private static void sync(ServerLevel level) {
        if (TRACKED.isEmpty() && !REMOVED.containsKey(level)) return;
        long now = level.getGameTime();
        List<CountermeasureSalvoPayload.State> states = collectUpdates(level, now);
        List<UUID> removed = REMOVED.remove(level);
        if (removed == null) removed = List.of();
        if (states.isEmpty() && removed.isEmpty()) return;
        for (var player : level.getServer().getPlayerList().getPlayers()) {
            if (MianbaoMissileCompat.getRootServerLevel(player) != level) continue;
            Vec3 viewer = MianbaoMissileCompat.getWorldPosition(player);
            List<CountermeasureSalvoPayload.State> visible = states.stream().filter(state ->
                    state.position().distanceToSqr(viewer) <= CountermeasureSalvoPayload.VISUAL_RANGE_SQR).toList();
            int batchSize = CountermeasureSalvoPayload.MAX_ROUNDS;
            for (int offset = 0; offset < Math.max(visible.size(), removed.size()); offset += batchSize) {
                PacketDistributor.sendToPlayer(player, new CountermeasureSalvoPayload(level.dimension().location(), now,
                        visible.subList(Math.min(offset, visible.size()), Math.min(offset + batchSize, visible.size())),
                        removed.subList(Math.min(offset, removed.size()), Math.min(offset + batchSize, removed.size()))));
            }
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        TRACKED.clear();
        REMOVED.clear();
        RELEASED.clear();
    }

    static boolean radarSpeedEligible(Vec3 missilePosition, Vec3 targetPosition, Vec3 targetVelocity) {
        if (!finite(missilePosition) || !finite(targetPosition) || !finite(targetVelocity)) return false;
        Vec3 sight = targetPosition.subtract(missilePosition);
        return sight.lengthSqr() >= 1.0e-8
                && Math.abs(targetVelocity.dot(sight.normalize())) * 20.0 < RADAR_MAX_TARGET_RADIAL_SPEED;
    }

    public static Vec3 advanceVelocity(Vec3 velocity, boolean chaff) {
        return chaff ? velocity.scale(0.83).add(0, -0.004, 0)
                : velocity.scale((double) 0.99F).add(0, -0.02, 0);
    }

    static boolean finite(Vec3 vector) {
        return vector != null && Double.isFinite(vector.x)
                && Double.isFinite(vector.y) && Double.isFinite(vector.z);
    }

    static record TrackedFlare(Entity entity, Set<UUID> carrierIds, boolean chaff) {
        TrackedFlare(Entity entity, Set<UUID> carrierIds) {
            this(entity, carrierIds, false);
        }

        boolean succeeds() {
            return entity.getRandom().nextDouble() < (chaff ? CHAFF_DECOY_CHANCE : FLARE_DECOY_CHANCE);
        }
    }

    static final class LaunchScope implements AutoCloseable {
        private final LaunchScope previous;
        private final Set<UUID> carrierIds;
        private Entity captured;

        LaunchScope(LaunchScope previous, Set<UUID> carrierIds) {
            this.previous = previous;
            this.carrierIds = carrierIds;
        }

        Entity captured() { return captured; }

        @Override
        public void close() {
            if (previous == null) ACTIVE_LAUNCH.remove();
            else ACTIVE_LAUNCH.set(previous);
        }
    }

    private static final class Flight {
        private final Entity adapter;
        private final ServerLevel level;
        private final Set<UUID> carrierIds;
        private final boolean chaff;
        private final long launchedAt;
        private boolean unsent = true;

        Flight(Entity adapter, ServerLevel level, Set<UUID> carrierIds, boolean chaff, long launchedAt) {
            this.adapter = adapter;
            this.level = level;
            this.carrierIds = carrierIds;
            this.chaff = chaff;
            this.launchedAt = launchedAt;
        }
    }

    private MianbaoCountermeasureManager() {}
}
