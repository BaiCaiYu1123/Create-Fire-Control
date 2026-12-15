package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.config.MissileSettings;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.network.MathematicalMissilePayload;
import com.hooya.stabilizedturret.mixin.MathematicalMissileEntityAccess;
import com.hooya.stabilizedturret.mixin.MathematicalMissileImpactAccess;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.*;

/** Runs mathematical flight and publishes the launch visuals that lead into it. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class MathematicalMissileManager {
    private static final Map<UUID, Shot> ACTIVE = new LinkedHashMap<>();
    private static final Map<UUID, Shot> NATIVE_RELEASES = new LinkedHashMap<>();
    private static final Map<ServerLevel, RocketTerrainCache> TERRAIN = new IdentityHashMap<>();
    private static final Map<ServerLevel, List<UUID>> REMOVED = new IdentityHashMap<>();
    public static final int CARRIER_RENDER_TICKS = 20;

    private record Mount(UUID body, Vec3 localOrigin) {}

    private static final class Shot {
        final Entity adapter;
        final ServerLevel root;
        final Set<UUID> carrierBodies;
        final ArrayDeque<GuidedMissileFlight.Step> pending = new ArrayDeque<>();
        Vec3 previous;
        long advanced = Long.MIN_VALUE;
        long releaseTick = Long.MIN_VALUE;
        Mount mount;
        Shot(Entity adapter, ServerLevel root, Vec3 position) {
            this.adapter = adapter;
            this.root = root;
            this.carrierBodies = AircraftCarrierCollision.bodies(adapter);
            previous = position;
        }
    }

    public static int activeCount() { return ACTIVE.size(); }
    public static double groundHeight(ServerLevel root, double x, double z) {
        return TERRAIN.computeIfAbsent(root, RocketTerrainCache::new).groundHeight(x, z);
    }
    static boolean countermeasureHitsTerrain(ServerLevel root, Vec3 from, Vec3 to) {
        var contact = TERRAIN.computeIfAbsent(root, RocketTerrainCache::new).sweep(from, to);
        return contact.ready() && contact.hit() != null;
    }
    public static boolean contains(Entity entity) {
        Shot shot = entity == null ? null : ACTIVE.get(entity.getUUID());
        return shot != null && shot.adapter == entity;
    }
    public static ServerLevel root(Entity entity) { return ACTIVE.get(entity.getUUID()).root; }
    public static Entity find(ServerLevel root, UUID id) {
        Shot shot = ACTIVE.get(id);
        return shot != null && shot.root == root && !shot.adapter.isRemoved() ? shot.adapter : null;
    }
    public static List<Entity> missiles(ServerLevel root) {
        return ACTIVE.values().stream().filter(shot -> shot.root == root && !shot.adapter.isRemoved())
                .map(shot -> shot.adapter).toList();
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void capture(EntityJoinLevelEvent event) {
        Entity missile = event.getEntity();
        if (event.getLevel().isClientSide() || !GuidedMissileMode.eligible(missile)) return;
        var data = missile.getPersistentData();
        boolean adopted = data.getBoolean("CreateFireControlAircraftGuided")
                || data.getBoolean("CreateFireControlAaGuided")
                || data.getBoolean("CreateFireControlDisplayGuided")
                || data.getBoolean("CreateFireControlCruiseGuided");
        if (!adopted) return;
        if (!GuidedMissileMode.mathematical(missile)) {
            if (!event.loadedFromDisk() && missile.tickCount == 0 && "math".equals(data.getString(GuidedMissileMode.ROUTE))
                    && AirToAirMissileFlight.managed(missile) && AirToAirMissileFlight.poweredAge(missile) < 0) {
                trackNativeRelease(missile);
            }
            return;
        }
        if (!contains(missile)) {
            Shot shot = registerAdapter(missile);
            if (shot == null) return;
            if (!event.loadedFromDisk() && missile.tickCount == 0 && data.getBoolean("CreateFireControlAircraftGuided")) {
                shot.mount = mountAtLaunch(shot);
                // The movement interval starts after the rack's release tick.
                if (shot.mount != null) shot.releaseTick = shot.root.getGameTime();
                event.setCanceled(true);
                // Queue the first flight model before the launch call returns and the rack syncs its empty slot.
                publishFirstFrame(shot, false);
                return;
            }
        }
        event.setCanceled(true);
    }

    /** Called by Mianbao after its native drop and ignition transition have completed. */
    public static boolean handoffReleasedAircraftMissile(Entity missile) {
        if (missile.isRemoved() || contains(missile) || !GuidedMissileMode.mathematical(missile)
                || !missile.getPersistentData().getBoolean("CreateFireControlAircraftGuided")) return false;
        ServerLevel root = MianbaoMissileCompat.getRootServerLevel(missile);
        if (root == null || missile.level() != root || root.getEntity(missile.getUUID()) != missile) return false;
        Vec3 previous = MianbaoMissileCompat.getWorldPosition(missile, missile.getPosition(0));
        Shot shot = registerAdapter(missile);
        if (shot == null) return false;
        if (finite(previous)) shot.previous = previous;
        // Leave the old client model available while the new model reads its display position.
        try {
            publishFirstFrame(shot, false);
        } finally {
            missile.setRemoved(Entity.RemovalReason.UNLOADED_TO_CHUNK);
            missile.revive();
        }
        return true;
    }

    private static Shot registerAdapter(Entity missile) {
        ServerLevel root = MianbaoMissileCompat.getRootServerLevel(missile);
        Vec3 position = MianbaoMissileCompat.getWorldPosition(missile);
        Vec3 velocity = MianbaoMissileCompat.getWorldVelocity(missile);
        if (root == null || !finite(position) || !finite(velocity)) return null;
        missile.setPos(position.x, position.y, position.z);
        missile.setDeltaMovement(velocity);
        ((MathematicalMissileEntityAccess) missile).createFireControl$setAdapterLevel(root);
        Vec3 heading = MianbaoAircraftGuidanceHandler.flightHeading(missile);
        if (heading != null) rotate(missile, heading, true);
        Shot shot = new Shot(missile, root, position);
        Shot release = NATIVE_RELEASES.remove(missile.getUUID());
        if (release != null) shot.mount = release.mount;
        ACTIVE.put(missile.getUUID(), shot);
        return shot;
    }

    private static void trackNativeRelease(Entity missile) {
        ServerLevel root = MianbaoMissileCompat.getRootServerLevel(missile);
        Vec3 position = MianbaoMissileCompat.getWorldPosition(missile);
        if (root == null || !finite(position)) return;
        Shot release = new Shot(missile, root, position);
        release.mount = mountAtLaunch(release);
        if (release.mount == null) return;
        NATIVE_RELEASES.put(missile.getUUID(), release);
        publishFirstFrame(release, true);
    }

    private static Mount mountAtLaunch(Shot shot) {
        UUID bodyId = MianbaoAircraftGuidanceHandler.launchBody(shot.adapter);
        var container = SubLevelContainer.getContainer(shot.root);
        var body = bodyId == null || container == null ? null : container.getSubLevel(bodyId);
        if (body == null || body.isRemoved()) return null;
        Vec3 local = body.logicalPose().transformPositionInverse(shot.previous);
        return finite(local) ? new Mount(bodyId, local) : null;
    }

    private static MathematicalMissilePayload.CarrierFrame carrierFrame(Shot shot, boolean nativeRelease) {
        if (shot.mount == null) return null;
        var state = snapshot(shot);
        double age = AirToAirMissileFlight.managed(shot.adapter) ? state.airEngineAge() : state.age();
        if (!nativeRelease && age >= CARRIER_RENDER_TICKS) return null;
        var container = SubLevelContainer.getContainer(shot.root);
        var body = container == null ? null : container.getSubLevel(shot.mount.body());
        if (body == null || body.isRemoved()) return null;
        Vec3 local = shot.mount.localOrigin();
        Vec3 anchor = body.logicalPose().transformPosition(local);
        Vec3 previous = state.age() == 0 ? anchor : body.lastPose().transformPosition(local);
        Vec3 velocity = MianbaoAircraftCompat.carrierVelocityAtPoint(body, local);
        if (!finite(anchor) || !finite(previous) || !finite(velocity)) return null;
        return new MathematicalMissilePayload.CarrierFrame(singleFrame(shot, state), shot.mount.body(), local,
                previous, anchor, velocity, rackReleasePose(shot.adapter, age, nativeRelease));
    }

    /** Both the public model and the observer must run the same native drop and blend animation. */
    static CompoundTag rackReleasePose(Entity missile, double age, boolean nativeRelease) {
        var data = missile.getPersistentData();
        if (!data.contains(FarMissileIgnitionHeading.RELEASE_TAG, net.minecraft.nbt.Tag.TAG_COMPOUND)
                || (!nativeRelease && age >= 5)) return null;
        CompoundTag release = data.getCompound(FarMissileIgnitionHeading.RELEASE_TAG).copy();
        release.putInt("VisualAge", age < 0 ? release.getInt("Age") : 10 + (int) age);
        return release;
    }

    private static MathematicalMissilePayload singleFrame(Shot shot, MathematicalMissilePayload.State state) {
        return new MathematicalMissilePayload(shot.root.dimension().location(), shot.root.getGameTime(), List.of(state), List.of());
    }

    private static void publishFirstFrame(Shot shot, boolean nativeRelease) {
        var frame = carrierFrame(shot, nativeRelease);
        var payload = nativeRelease || frame != null ? null : singleFrame(shot, snapshot(shot));
        for (var player : shot.root.getServer().getPlayerList().getPlayers()) {
            if (MianbaoMissileCompat.getRootServerLevel(player) == shot.root
                    && visibleTo(shot, MianbaoMissileCompat.getWorldPosition(player))) {
                if (frame != null && supportsCarrierFrames(player)) PacketDistributor.sendToPlayer(player, frame);
                else if (!nativeRelease) PacketDistributor.sendToPlayer(player, payload == null ? frame.flight() : payload);
            }
        }
    }

    private static boolean supportsCarrierFrames(ServerPlayer player) {
        return player.connection.hasChannel(MathematicalMissilePayload.CarrierFrame.TYPE);
    }

    private static boolean visibleTo(Shot shot, Vec3 viewer) {
        return MianbaoMissileCompat.getWorldPosition(shot.adapter).distanceToSqr(viewer) <= 20000.0 * 20000.0;
    }

    private static MathematicalMissilePayload.State snapshot(Shot shot) {
        Entity missile = shot.adapter;
        return new MathematicalMissilePayload.State(missile.getUUID(),
                BuiltInRegistries.ENTITY_TYPE.getKey(missile.getType()), shot.previous,
                MianbaoMissileCompat.getWorldPosition(missile), MianbaoMissileCompat.getWorldVelocity(missile), missile.getYRot(), missile.getXRot(),
                missile.yRotO, missile.xRotO, missile.tickCount,
                AirToAirMissileFlight.managed(missile) ? AirToAirMissileFlight.poweredAge(missile)
                        : missile.getPersistentData().getDouble("fadongji1"),
                missile.getPersistentData().getDouble("fadongji"),
                missile.getPersistentData().getDouble("time"), MianbaoRackScale.get(missile));
    }

    static boolean waitsForFirstMovement(Entity missile) {
        Shot shot = ACTIVE.get(missile.getUUID());
        return shot != null && shot.releaseTick == shot.root.getGameTime();
    }

    /** Called at the original device's post-tick movement boundary, at most once per tick. */
    public static boolean advance(Entity missile) {
        Shot shot = ACTIVE.get(missile.getUUID());
        long now = shot.root.getGameTime();
        if (shot.releaseTick == now || shot.advanced == now || missile.isRemoved()) return false;
        shot.advanced = now;
        Vec3 position = missile.position(), velocity = missile.getDeltaMovement();
        if (!finite(position) || !finite(velocity)) { missile.discard(); return false; }
        missile.setOldPosAndRot();
        // Query water only in already-loaded chunks. No getBlockState on remote terrain.
        boolean water = TERRAIN.computeIfAbsent(shot.root, RocketTerrainCache::new).inWater(position);
        var step = GuidedMissileFlight.step(position, velocity, !missile.isNoGravity(), water);
        shot.previous = step.from();
        missile.setPos(step.to().x, step.to().y, step.to().z);
        missile.setDeltaMovement(step.afterArrow());
        missile.tickCount++;
        // Device guidance owns each model's timed lifetime in both flight modes.
        // Do not truncate a live guided shot at the legacy 4096-block radius.
        boolean antiRadiation = MianbaoAircraftCompat.isAntiRadiation(MianbaoAircraftCompat.typeOf(missile));
        // Building height is not an airspace boundary for guided flight.
        int fallbackLifetime = LandAttackMissileFlight.managed(missile)
                ? MissileSettings.lifetimeTicks(missile) : Math.max(MissileSettings.lifetimeTicks(missile), AirToAirMissileFlight.fallbackLifetimeTicks(missile));
        if (missile.tickCount > fallbackLifetime
                || !antiRadiation && step.to().y < shot.root.getMinBuildHeight() - 64
                || !shot.root.getWorldBorder().isWithinBounds(step.to())) missile.discard();
        advanceNativeEngine(missile);
        Vec3 heading = MianbaoAircraftGuidanceHandler.flightHeading(missile);
        if (heading != null) rotate(missile, heading, false);
        else rotate(missile, velocity, missile.yRotO == 0 && missile.xRotO == 0);
        int safety = missile.getPersistentData().contains("CreateFireControlSafetyTicks")
                ? missile.getPersistentData().getInt("CreateFireControlSafetyTicks") : 10;
        if (MianbaoAircraftGuidanceHandler.isFollowingChaffCue(missile)) {
            shot.pending.clear();
            return true;
        }
        boolean grace = missile.getPersistentData().getBoolean("CreateFireControlCountermeasureDecoyed")
                && missile.tickCount <= missile.getPersistentData().getInt("CreateFireControlCountermeasureGraceUntil");
        if (MissileFuseSafety.armed(missile, safety) && !grace && !missile.noPhysics) shot.pending.addLast(step);
        collide(shot);
        return true;
    }

    private static void advanceNativeEngine(Entity missile) {
        var data = missile.getPersistentData();
        var aircraft = MianbaoAircraftCompat.typeOf(missile);
        var cruise = MianbaoCruiseMissileCompat.missileType(missile);
        var profile = MianbaoMissileFlightProfile.of(BuiltInRegistries.ENTITY_TYPE.getKey(missile.getType()).getPath());
        String timer = profile.timer();
        double previousAge = data.getDouble(timer);
        double age = previousAge + 1;
        data.putDouble(timer, age);
        // Cruise native velocity writes are already suppressed by Mianbao's
        // FireControlGuidanceCompat. The device supplies the next velocity.
        if (cruise != null) {
            MianbaoCruiseMissileCompat.playMathematicalIgnition(missile, cruise, previousAge, age);
            // The controlling display owns the shared 120-second lifetime.
            if (cruise.cluster() && age >= 50 && !data.getBoolean("分裂")
                    && missile.getDeltaMovement().y < 0 && data.getBoolean("坐标模式")) {
                Vec3 target = new Vec3(data.getDouble("x_target"), data.getDouble("y_target"), data.getDouble("z_target"));
                if (target.distanceToSqr(missile.position()) <= 150 * 150) splitCluster(missile);
            }
            return;
        }
        missile.setNoGravity(true);
        missile.setDeltaMovement(missile.getDeltaMovement().scale(profile.motorMultiplier(age)));
    }

    /** Same native launch API, velocity, 24 rounds and scatter; no parent flight tick/commands. */
    private static void splitCluster(Entity missile) {
        ServerLevel root = MianbaoMissileCompat.getRootServerLevel(missile);
        var type = BuiltInRegistries.ENTITY_TYPE.getOptional(net.minecraft.resources.ResourceLocation.parse("mianbaos_modernwarfare:littlebomb")).orElse(null);
        if (type == null) return;
        Vec3 velocity = missile.getDeltaMovement();
        for (int index = 0; index < 24; index++) {
            Entity child = type.create(root);
            if (!(child instanceof net.minecraft.world.entity.projectile.Projectile projectile)) continue;
            child.setPos(missile.position()); child.setSilent(true);
            if (child instanceof net.minecraft.world.entity.projectile.AbstractArrow arrow) arrow.setBaseDamage(5);
            try { child.getClass().getMethod("setKnockback", int.class).invoke(child, 1); }
            catch (ReflectiveOperationException ignored) { /* Newer native versions can omit legacy knockback. */ }
            var random = net.minecraft.util.RandomSource.create();
            projectile.shoot(velocity.x + random.nextDouble() * 4 - 2,
                    velocity.y + random.nextDouble() * 4 - 2, velocity.z + random.nextDouble() * 4 - 2,
                    (float) velocity.length(), 10);
            if (!MianbaoBombProjectileHandler.adoptMathematicalCruiseChild(root, child)) root.addFreshEntity(child);
        }
        root.playSound(null, missile.blockPosition(), net.minecraft.sounds.SoundEvents.STONE_BUTTON_CLICK_OFF,
                net.minecraft.sounds.SoundSource.VOICE, 1, 1);
        missile.getPersistentData().putBoolean("分裂", true);
    }

    private static void collide(Shot shot) {
        RocketTerrainCache terrain = TERRAIN.computeIfAbsent(shot.root, RocketTerrainCache::new);
        // Unknown terrain pauses authoritative collision resolution, not rendering.
        // Bounded by the missile's existing maximum lifetime.
        for (int checked = 0; checked < 8 && !shot.pending.isEmpty(); checked++) {
            var step = shot.pending.peekFirst();
            var terrainHit = terrain.sweep(step.from(), step.to());
            if (!terrainHit.ready()) break;
            shot.pending.removeFirst();
            var structure = SableMissileFuze.firstBlockContact(shot.root, step.from(), step.to(), shot.carrierBodies);
            var access = (MathematicalMissileImpactAccess) shot.adapter;
            var target = ProjectileUtil.getEntityHitResult(shot.root, shot.adapter, step.from(), step.to(),
                    shot.adapter.getBoundingBox().move(step.from().subtract(shot.adapter.position()))
                            .expandTowards(step.incoming()).inflate(1), entity -> access.createFireControl$canHit(entity)
                            && !entity.isSpectator() && !MianbaoCountermeasureCompat.isCountermeasure(entity));
            Vec3 hit = nearest(step.from(), terrainHit.hit(), structure == null ? null : structure.position(),
                    target == null ? null : target.getLocation());
            if (hit != null) {
                Entity missile = shot.adapter;
                var face = net.minecraft.core.Direction.getNearest(-step.incoming().x, -step.incoming().y, -step.incoming().z);
                net.minecraft.world.phys.HitResult result = target != null && hit == target.getLocation() ? target
                        : structure != null && hit == structure.position() ? new SableMissileFuze.StructureHit(structure, face)
                        : new net.minecraft.world.phys.BlockHitResult(hit,
                        face,
                        net.minecraft.core.BlockPos.containing(hit), false);
                Vec3 after = missile.position(), afterVelocity = missile.getDeltaMovement();
                // Arrow impacts run before its movement. Some native warheads use
                // source position and others use HitResult: preserve that distinction.
                missile.setPos(step.from().x, step.from().y, step.from().z);
                missile.setDeltaMovement(step.incoming());
                if (!net.neoforged.neoforge.event.EventHooks.onProjectileImpact(
                        (net.minecraft.world.entity.projectile.Projectile) missile, result)) access.createFireControl$impact(result);
                if (!missile.isRemoved()) {
                    missile.setPos(after.x, after.y, after.z);
                    missile.setDeltaMovement(afterVelocity);
                }
                terrain.invalidate(hit);
                shot.pending.clear();
                break;
            }
        }
    }

    private static Vec3 nearest(Vec3 origin, Vec3... points) {
        Vec3 best = null;
        for (Vec3 point : points) if (point != null && (best == null
                || point.distanceToSqr(origin) < best.distanceToSqr(origin))) best = point;
        return best;
    }

    private static void rotate(Entity missile, Vec3 direction, boolean initialize) {
        double horizontal = Math.hypot(direction.x, direction.z);
        float yaw = (float) (Mth.atan2(direction.x, direction.z) * 180.0F / (float) Math.PI);
        float pitch = (float) (Mth.atan2(direction.y, horizontal) * 180.0F / (float) Math.PI);
        if (initialize) {
            missile.yRotO = yaw;
            missile.xRotO = pitch;
        }
        missile.setYRot(lerpRotation(missile.yRotO, yaw));
        missile.setXRot(lerpRotation(missile.xRotO, pitch));
    }

    private static float lerpRotation(float previous, float current) {
        while (current - previous < -180) previous -= 360;
        while (current - previous >= 180) previous += 360;
        return Mth.lerp(.2F, previous, current);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void sync(ServerTickEvent.Post event) {
        if (ACTIVE.isEmpty() && NATIVE_RELEASES.isEmpty() && REMOVED.isEmpty()) return;
        Iterator<Shot> iterator = ACTIVE.values().iterator();
        while (iterator.hasNext()) {
            Shot shot = iterator.next();
            if (shot.adapter.isRemoved()) {
                REMOVED.computeIfAbsent(shot.root, ignored -> new ArrayList<>()).add(shot.adapter.getUUID());
                iterator.remove();
            }
        }
        for (ServerLevel root : event.getServer().getAllLevels()) {
            Map<UUID, MathematicalMissilePayload.CarrierFrame> carriers = new HashMap<>();
            for (var shot : ACTIVE.values()) {
                if (shot.root != root || shot.mount == null) continue;
                var frame = carrierFrame(shot, false);
                if (frame == null) shot.mount = null;
                else carriers.put(shot.adapter.getUUID(), frame);
            }
            Map<UUID, MathematicalMissilePayload.CarrierFrame> drops = new HashMap<>();
            var nativeIterator = NATIVE_RELEASES.values().iterator();
            while (nativeIterator.hasNext()) {
                Shot shot = nativeIterator.next();
                if (shot.root != root) continue;
                var frame = shot.adapter.isRemoved() || AirToAirMissileFlight.poweredAge(shot.adapter) > 5
                        ? null : carrierFrame(shot, true);
                if (frame == null) {
                    REMOVED.computeIfAbsent(root, ignored -> new ArrayList<>()).add(shot.adapter.getUUID());
                    nativeIterator.remove();
                } else {
                    drops.put(shot.adapter.getUUID(), frame);
                    shot.previous = frame.flight().states().getFirst().position();
                }
            }
            List<UUID> removed = REMOVED.remove(root);
            if (removed == null) removed = List.of();
            final List<UUID> removals = removed;
            for (var player : event.getServer().getPlayerList().getPlayers()) {
                if (MianbaoMissileCompat.getRootServerLevel(player) != root) continue;
                Vec3 viewer = MianbaoMissileCompat.getWorldPosition(player);
                boolean carrierFrames = supportsCarrierFrames(player);
                if (carrierFrames) {
                    for (var frame : drops.values()) {
                        if (frame.flight().states().getFirst().position().distanceToSqr(viewer) <= 20000.0 * 20000.0)
                            PacketDistributor.sendToPlayer(player, frame);
                    }
                }
                List<MathematicalMissilePayload.State> states = new ArrayList<>();
                for (var shot : ACTIVE.values()) {
                    if (shot.root != root || !visibleTo(shot, viewer)) continue;
                    var frame = carriers.get(shot.adapter.getUUID());
                    if (carrierFrames && frame != null) PacketDistributor.sendToPlayer(player, frame);
                    else states.add(frame == null ? snapshot(shot) : frame.flight().states().getFirst());
                }
                // Bounded packet size without dropping shots from a large launch wave.
                for (int offset = 0; offset < states.size(); offset += MathematicalMissilePayload.MAX_STATES) {
                    PacketDistributor.sendToPlayer(player, new MathematicalMissilePayload(root.dimension().location(),
                            root.getGameTime(), states.subList(offset, Math.min(states.size(), offset + MathematicalMissilePayload.MAX_STATES)),
                            offset == 0 ? removals : List.of()));
                }
                if (states.isEmpty() && !removals.isEmpty()) PacketDistributor.sendToPlayer(player,
                        new MathematicalMissilePayload(root.dimension().location(), root.getGameTime(), List.of(), removals));
            }
        }
    }

    @SubscribeEvent public static void stop(ServerStoppingEvent event) {
        ACTIVE.clear(); NATIVE_RELEASES.clear(); TERRAIN.clear(); REMOVED.clear();
    }
    private static boolean finite(Vec3 value) {
        return value != null && Double.isFinite(value.x) && Double.isFinite(value.y) && Double.isFinite(value.z);
    }
    private MathematicalMissileManager() {}
}
