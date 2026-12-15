package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.content.controller.MianbaoRackScale;

import com.hooya.stabilizedturret.config.FireControlSettings;
import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.AirToAirMissileFlight;
import com.hooya.stabilizedturret.content.controller.MathematicalMissileManager;
import com.hooya.stabilizedturret.content.controller.GuidedMissileFlight;
import com.hooya.stabilizedturret.content.controller.MianbaoAircraftCompat;
import com.hooya.stabilizedturret.content.controller.MianbaoBallisticMissileCompat;
import com.hooya.stabilizedturret.content.controller.MianbaoMissileFlightProfile;
import com.hooya.stabilizedturret.content.controller.LandAttackMissileFlight;
import com.hooya.stabilizedturret.mixin.client.NativeMissileParticleFactory;
import com.hooya.stabilizedturret.network.MathematicalMissilePayload;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.util.*;

/** Original entity renderers and original particle providers, with a one-tick prepared timeline. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class MathematicalMissileVisuals {
    public static final String VISUAL = "CreateFireControlMathematicalMissileVisual";
    private static final Map<UUID, Visual> ACTIVE = new HashMap<>();
    private static ClientLevel trackedLevel;
    private static long animationTick;
    private static int nextId = -3_000_000;
    private static final class Visual {
        final Entity model;
        MathematicalMissilePayload.State state;
        long received, serverTick = Long.MIN_VALUE;
        MathematicalMissilePayload.CarrierFrame carrier;
        Vec3 positionCorrection = Vec3.ZERO;
        double correctionStart, correctionEnd;
        final List<ScheduledParticle> prepared = new ArrayList<>();
        final List<ScheduledSound> sounds = new ArrayList<>();
        Visual(Entity model) { this.model = model; }
        void cancelFuture() { prepared.forEach(ScheduledParticle::cancelFuture); prepared.clear(); sounds.clear(); }
    }

    public static Entity find(UUID id) { Visual visual = ACTIVE.get(id); return visual == null ? null : visual.model; }

    static CompoundTag rackRelease(UUID id, long viewTick) {
        Visual visual = ACTIVE.get(id);
        return visual == null || visual.carrier == null || visual.serverTick < viewTick
                || trackedLevel != Minecraft.getInstance().level ? null : visual.carrier.release();
    }

    static void applyRackRelease(Entity model, CompoundTag release) {
        if (release == null) model.getPersistentData().remove("MianbaoFarRackRelease");
        else model.getPersistentData().put("MianbaoFarRackRelease", release.copy());
    }

    /** Native models read motion for their orientation. Supply the flight pose only during drawing. */
    public static Vec3 rendererMotion(Entity model, float partial, Vec3 movement) {
        var type = MianbaoAircraftCompat.typeOf(model);
        if (type == null) return movement;
        boolean airToAir = MianbaoAircraftCompat.isAirToAir(type);
        Visual visual = ACTIVE.get(model.getUUID());
        boolean observed = ClientWeaponViewState.isObservedModel(model);
        double speed = Math.max(1.0e-3, movement.length());
        if (visual != null && (model == visual.model || observed)) {
            var state = visual.state;
            double elapsed = renderElapsed(visual, partial);
            float poseTime = airToAir ? (float) Math.min(elapsed, 1.0) : partial;
            float yaw = Mth.rotLerp(poseTime, state.previousYaw(), state.yaw());
            float pitch = Mth.rotLerp(poseTime, state.previousPitch(), state.pitch());
            Vec3 attitude = Vec3.directionFromRotation(-pitch, -yaw);
            if (airToAir) {
                double age = state.airEngineAge() < 0 ? state.airEngineAge() : state.airEngineAge() + elapsed - 1;
                Vec3 travel = movement;
                if (!observed) travel = elapsed < 1 ? state.position().subtract(state.previous()) : state.velocity();
                attitude = flightVisualDirection(type, attitude, travel, movement, age);
            }
            return attitude.scale(speed);
        }
        Entity remote = observed ? MissileLongRangeEffects.getRemoteVisual(model.getUUID()) : model;
        var rotation = MianbaoBallisticMissileCompat.remoteRenderRotation(remote);
        if (rotation == null) return movement;
        Vector3f axis = rotation.transform(new Vector3f(0, 1, 0));
        Vec3 attitude = new Vec3(axis.x, axis.y, axis.z);
        if (airToAir && AirToAirMissileFlight.managed(remote)) {
            int age = AirToAirMissileFlight.poweredAge(remote);
            Vec3 travel = observed ? movement : remote.position().subtract(MissileLongRangeEffects.remoteRenderStart(remote));
            attitude = flightVisualDirection(type, attitude, travel, movement, age < 0 ? age : age + partial - 1);
        }
        return attitude.scale(speed);
    }

    private static Vec3 flightVisualDirection(MianbaoAircraftCompat.WeaponType type, Vec3 attitude,
                                             Vec3 travel, Vec3 velocity, double poweredAge) {
        // The launch pose owns the initial frames. Join the displayed trajectory as it enters maneuvering flight.
        double blend = Mth.clamp(poweredAge - MianbaoAircraftCompat.maneuverDelayTicks(type), 0, 1);
        if (blend == 0) return attitude;
        if (travel.lengthSqr() < 1.0e-8) travel = velocity;
        if (travel.lengthSqr() < 1.0e-8) return attitude;
        Vec3 tangent = travel.normalize();
        if (blend == 1) return tangent;
        var axis = attitude.toVector3f();
        var turn = new Quaternionf().rotationTo(axis, tangent.toVector3f());
        return new Vec3(new Quaternionf().slerp(turn, (float) blend).transform(axis));
    }

    static void beginObservation(UUID id) {
        Visual visual = ACTIVE.get(id);
        if (visual != null) visual.cancelFuture();
    }

    /** Model, observer camera and native trail must use the same prepared timeline. */
    public static Vec3 renderPosition(UUID id, float partial) {
        Visual visual = ACTIVE.get(id);
        return visual == null || visual.state == null || trackedLevel != Minecraft.getInstance().level
                ? null : renderPosition(visual, partial);
    }

    private static Vec3 renderPosition(Visual visual, float partial) {
        Vec3 position = trajectoryPosition(visual, partial);
        double now = animationTick + partial;
        if (now >= visual.correctionEnd) return position;
        double weight = Mth.clamp((visual.correctionEnd - now) / (visual.correctionEnd - visual.correctionStart), 0, 1);
        return position.add(visual.positionCorrection.scale(weight));
    }

    private static Vec3 trajectoryPosition(Visual visual, float partial) {
        double elapsed = renderElapsed(visual, partial);
        var s = visual.state;
        Vec3 position = s.age() == 0 ? s.position().add(s.velocity().scale(elapsed))
                : elapsed < 1 ? s.previous().lerp(s.position(), elapsed)
                : s.position().add(s.velocity().scale(elapsed - 1));
        if (visual.carrier == null) return position;
        Vec3 renderedAnchor = renderCarrierAnchor(trackedLevel, visual.carrier, partial);
        return renderedAnchor == null ? position : followCarrier(position, visual.carrier, renderedAnchor, elapsed);
    }

    static Vec3 followCarrier(Vec3 position, MathematicalMissilePayload.CarrierFrame carrier, Vec3 renderedAnchor,
                              double elapsed) {
        var state = carrier.flight().states().getFirst();
        // Sample the rack at the same authoritative time as the missile, then use the rack's local render time.
        Vec3 serverAnchor = state.age() == 0 ? carrier.anchor().add(carrier.anchorVelocity().scale(elapsed))
                : elapsed < 1 ? carrier.previousAnchor().lerp(carrier.anchor(), elapsed)
                : carrier.anchor().add(carrier.anchorVelocity().scale(elapsed - 1));
        double age = state.airEngineAge() < 0 ? state.age() : state.airEngineAge();
        double weight = isDropping(carrier) ? 1
                : Mth.clamp((MathematicalMissileManager.CARRIER_RENDER_TICKS - age) / 5.0, 0, 1);
        return position.add(renderedAnchor.subtract(serverAnchor).scale(weight));
    }

    private static double renderElapsed(Visual visual, float partial) {
        return Mth.clamp(animationTick - visual.received + partial, 0, 2);
    }

    static Boolean emitting(UUID id) {
        Visual visual = ACTIVE.get(id);
        if (visual == null || visual.state == null) return null;
        var s = visual.state;
        var profile = MianbaoMissileFlightProfile.of(s.type().getPath());
        double timer = switch (profile.timer()) {
            case "time" -> s.cruiseEngineAge();
            case "fadongji" -> s.groundEngineAge();
            default -> s.airEngineAge();
        };
        return profile.smoke(LandAttackMissileFlight.isTypePath(s.type().getPath()) ? s.age() + 1 : timer + 1);
    }

    /** Keep an ARM and its original particles inside the projection/fog range while it flies away. */
    public static float antiRadiationFarDistance() {
        var mc = Minecraft.getInstance();
        if (mc.level == null || trackedLevel != mc.level || ACTIVE.isEmpty()) return 0;
        var camera = mc.gameRenderer.getMainCamera();
        Vec3 origin = camera.getPosition(), forward = new Vec3(camera.getLookVector());
        double far = 0;
        for (Visual visual : ACTIVE.values()) {
            var state = visual.state;
            if (state == null || animationTick - visual.received > 40 || visual.model.isRemoved()
                    || !state.type().toString().equals("mianbaos_modernwarfare:antiradiationmissiletanshe")) continue;
            Vec3 relative = state.position().subtract(origin);
            double distance = relative.length();
            if (relative.dot(forward) > 0 && distance <= 20000)
                far = Math.max(far, distance + 1024);
        }
        return (float) far;
    }

    public static void accept(MathematicalMissilePayload payload) {
        accept(payload, null);
    }

    public static void accept(MathematicalMissilePayload.CarrierFrame carrier) {
        accept(carrier.flight(), carrier);
    }

    private static void accept(MathematicalMissilePayload payload, MathematicalMissilePayload.CarrierFrame carrier) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || !level.dimension().location().equals(payload.dimension())) return;
        ensureLevel(level);
        float partial = mc.getTimer().getGameTimeDeltaPartialTick(true);
        double now = animationTick + partial;
        for (UUID id : payload.removed()) {
            Visual visual = ACTIVE.remove(id);
            if (visual != null) { visual.cancelFuture(); visual.model.discard(); }
        }
        for (var state : payload.states()) {
            if (!finite(state.position()) || !finite(state.previous()) || !finite(state.velocity())) continue;
            Visual visual = ACTIVE.get(state.id());
            boolean firstFrame = visual == null;
            Vec3 displayStart = null;
            if (firstFrame) {
                var type = BuiltInRegistries.ENTITY_TYPE.getOptional(state.type()).orElse(null);
                Entity model = type == null ? null : type.create(level);
                if (model == null) continue;
                model.setId(nextId--); model.setUUID(state.id()); model.noPhysics = true;
                model.setNoGravity(true); model.setSilent(true);
                model.getPersistentData().putBoolean(VISUAL, true);
                model.getPersistentData().putBoolean("CreateFireControlRemoteVisual", true);
                visual = new Visual(model);
                if (state.age() == 0) {
                    Vec3 anchor = renderCarrierAnchor(level, carrier, partial);
                    displayStart = anchor == null ? state.position() : anchor.add(state.position().subtract(carrier.anchor()));
                } else if (MianbaoAircraftCompat.isAirToAir(MianbaoAircraftCompat.typeOf(model))) {
                    displayStart = MissileLongRangeEffects.takeHandoffPosition(level, state.id(), state.airEngineAge() <= 5);
                }
                if (finite(displayStart)) visual.correctionEnd = now + 2;
                else displayStart = null;
            } else {
                // A rack's first frame and its first completed movement can share the same server tick.
                if (payload.tick() < visual.serverTick || (payload.tick() == visual.serverTick
                        && state.age() <= visual.state.age()
                        && !(isDropping(visual.carrier) && !isDropping(carrier)))) continue;
                if (visual.carrier != null || carrier != null || now < visual.correctionEnd) displayStart = renderPosition(visual, partial);
            }
            if (visual.state != null && visual.state.position().add(visual.state.velocity())
                    .distanceToSqr(state.position()) > 1.0e-10) visual.cancelFuture();
            visual.prepared.removeIf(particle -> particle.started || !particle.isAlive());
            MianbaoRackScale.apply(visual.model, state.scale());
            visual.state = state; visual.received = animationTick; visual.serverTick = payload.tick();
            visual.carrier = carrier;
            applyRackRelease(visual.model, carrier == null ? null : carrier.release());
            if (displayStart != null) {
                if (carrier != null || visual.correctionEnd <= now) visual.correctionEnd = now + 2;
                visual.correctionStart = now;
                visual.positionCorrection = displayStart.subtract(trajectoryPosition(visual, partial));
            }
            visual.model.setYRot(state.yaw()); visual.model.yRotO = state.previousYaw();
            visual.model.setXRot(state.pitch()); visual.model.xRotO = state.previousPitch();
            visual.model.setDeltaMovement(state.velocity()); visual.model.tickCount = state.age();
            visual.model.setPos(state.position().x, state.position().y, state.position().z);
            if (firstFrame) ACTIVE.put(state.id(), visual);
            if (com.hooya.stabilizedturret.content.controller.MianbaoAircraftCompat.isAirToAir(
                    com.hooya.stabilizedturret.content.controller.MianbaoAircraftCompat.typeOf(visual.model))) {
                com.hooya.stabilizedturret.content.controller.AirToAirMissileFlight.acceptAge(visual.model, (int) state.airEngineAge());
                ClientWeaponViewState.acceptAirAge(state.id(), (int) state.airEngineAge());
                AirToAirMissileSounds.update(state.id(), visual.model);
            }
            if (state.age() > 0 && !isDropping(carrier)) prepare(level, visual);
        }
    }

    private static Vec3 renderCarrierAnchor(ClientLevel level, MathematicalMissilePayload.CarrierFrame carrier, float partial) {
        if (level == null || carrier == null || !finite(carrier.localOrigin()) || !finite(carrier.previousAnchor())
                || !finite(carrier.anchor()) || !finite(carrier.anchorVelocity())) return null;
        var container = SubLevelContainer.getContainer(level);
        if (container != null && container.getSubLevel(carrier.body()) instanceof ClientSubLevel body && !body.isRemoved()) {
            Vec3 world = body.renderPose(partial).transformPosition(carrier.localOrigin());
            if (finite(world)) return world;
        }
        return null;
    }

    private static boolean isDropping(MathematicalMissilePayload.CarrierFrame carrier) {
        return carrier != null && carrier.release() != null && !carrier.release().getBoolean("SoundPlayed");
    }

    private static void ensureLevel(ClientLevel level) {
        if (trackedLevel == level) return;
        ACTIVE.values().forEach(visual -> { visual.cancelFuture(); visual.model.discard(); });
        ACTIVE.clear(); trackedLevel = level; animationTick = 0;
    }

    @SubscribeEvent public static void clock(ClientTickEvent.Pre event) {
        ClientLevel level = Minecraft.getInstance().level;
        ensureLevel(level);
        if (level != null && !Minecraft.getInstance().isPaused()) animationTick++;
    }

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        ClientLevel level = Minecraft.getInstance().level;
        ensureLevel(level);
        if (level == null) return;
        ACTIVE.values().removeIf(visual -> {
            if (animationTick - visual.received <= 40) return false;
            visual.cancelFuture(); visual.model.discard(); return true;
        });
        if (!FireControlSettings.ribbonMissileSmoke()) return;
        for (Visual visual : ACTIVE.values()) {
            UUID id = visual.state.id();
            if (!MianbaoMissileExhaust.handles(visual.model) || ClientWeaponViewState.observes(id)) continue;
            boolean burning = animationTick - visual.received <= 2 && Boolean.TRUE.equals(emitting(id))
                    && AirToAirMissileFlight.emitting(visual.model);
            Vec3 movement = visual.state.velocity();
            Vec3 nozzleMotion = MianbaoMissileExhaust.usesStraightFlame(visual.model)
                    ? rendererMotion(visual.model, .5F, movement) : movement;
            MianbaoMissileExhaust.submit(visual.model, id, renderPosition(visual, 0), renderPosition(visual, 1),
                    nozzleMotion, burning);
        }
    }

    @SubscribeEvent public static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL || ACTIVE.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        // Entity shaders light world-space normals; the camera belongs in the shader model-view matrix.
        RenderSystem.getModelViewStack().pushMatrix().set(event.getModelViewMatrix()); RenderSystem.applyModelViewMatrix();
        try {
            PoseStack pose = new PoseStack();
            var buffers = mc.renderBuffers().bufferSource();
            Vec3 camera = event.getCamera().getPosition();
            float partial = event.getPartialTick().getGameTimeDeltaPartialTick(true);
            for (Visual visual : ACTIVE.values()) {
                double soundTime = animationTick + partial;
                visual.sounds.removeIf(sound -> sound.play(mc.level, soundTime));
                var s = visual.state;
                Vec3 position = renderPosition(visual, partial);
                if (position.distanceToSqr(camera) > 20000.0 * 20000.0) continue;
                Entity model = visual.model;
                Vec3 relative = position.subtract(camera);
                // The original renderer chooses model, texture, scale and animated UVs.
                int light = mc.getEntityRenderDispatcher().getPackedLightCoords(model, partial);
                mc.getEntityRenderDispatcher().render(model, relative.x, relative.y, relative.z,
                        model.getYRot(), partial, pose, buffers, light);
            }
            buffers.endBatch();
        } finally {
            RenderSystem.getModelViewStack().popMatrix(); RenderSystem.applyModelViewMatrix();
        }
    }

    private static void prepare(ClientLevel level, Visual visual) {
        var s = visual.state;
        String path = s.type().getPath();
        var profile = MianbaoMissileFlightProfile.of(path);
        boolean large = profile.large();
        double timer = switch (profile.timer()) {
            case "time" -> s.cruiseEngineAge();
            case "fadongji" -> s.groundEngineAge();
            default -> s.airEngineAge();
        };
        double next = LandAttackMissileFlight.isTypePath(path) ? s.age() + 1 : timer + 1;
        boolean observed = ClientWeaponViewState.observes(s.id());
        Vec3 end = s.position().add(s.velocity());
        if (!observed && profile.laserSpark() && next <= 200) {
            schedule(level, visual, "countermeasuretrail_1", end, Vec3.ZERO, visual.received + 2);
        }
        if (!observed && large && next >= 10 && next <= 20) {
            for (int radius = 0; radius < 8; radius++) {
                Vec3 spread = new Vec3(level.random.nextDouble() * 1.6 - .8,
                        level.random.nextDouble() * 1.6 - .8, level.random.nextDouble() * 1.6 - .8);
                schedule(level, visual, "newsmoke_4", end,
                        spread.subtract(s.velocity().scale(.99F)).scale(8 - radius), visual.received + 2);
            }
        }
        if (!profile.smoke(next) || observed) return; // Observer owns both nozzle particles and flight audio.
        float volume = large ? 10 : 1;
        if (!com.hooya.stabilizedturret.content.controller.AirToAirMissileFlight.managed(visual.model))
            visual.sounds.add(new ScheduledSound("missile_engine_far", end, volume,
                    1 + level.random.nextFloat() * .5F, visual.received + 2));
        boolean ribbon = MianbaoMissileExhaust.ribbonEnabled(visual.model);
        Vec3 nozzle = MianbaoRackScale.trailOrigin(visual.model, end, s.velocity());
        if (!ribbon) {
            // Same post-AbstractArrow velocity used by the native smoke procedure.
            Vec3 smokeVelocity = s.velocity().scale(0.99F);
            int count = GuidedMissileFlight.smokeCount(smokeVelocity);
            for (int i = 0; i < count; i++) {
                Vec3 position = GuidedMissileFlight.smokePosition(nozzle, smokeVelocity, i);
                double fraction = GuidedMissileFlight.smokeTimeFraction(smokeVelocity, i);
                schedule(level, visual, large ? "newsmoke_3" : "newsmoke_2", position,
                        new Vec3((level.random.nextDouble() * 2 - 1) * .75,
                                (level.random.nextDouble() * 2 - 1) * .75,
                                (level.random.nextDouble() * 2 - 1) * .75), visual.received + 1 + fraction);
            }
        }
        if (!ribbon || !MianbaoMissileExhaust.ownsFlame(visual.model)) {
            schedule(level, visual, path.equals("antiairmissiletanshe")
                    ? "newrocketmissiletrailsmall" : "newrocketmissiletrail", nozzle, Vec3.ZERO, visual.received + 2);
        }
    }

    private record ScheduledSound(String name, Vec3 position, float volume, float pitch, double at) {
        boolean play(ClientLevel level, double now) {
            if (now < at) return false;
            var sound = BuiltInRegistries.SOUND_EVENT.getOptional(ResourceLocation.fromNamespaceAndPath("mianbaos_modernwarfare", name));
            sound.ifPresent(event -> level.playLocalSound(position.x, position.y, position.z, event,
                    net.minecraft.sounds.SoundSource.NEUTRAL, volume, pitch, false));
            return true;
        }
    }

    private static void schedule(ClientLevel level, Visual visual, String name, Vec3 position, Vec3 velocity, double at) {
        var type = BuiltInRegistries.PARTICLE_TYPE.getOptional(ResourceLocation.fromNamespaceAndPath(
                "mianbaos_modernwarfare", name)).orElse(null);
        if (!(type instanceof ParticleOptions options)) return;
        var engine = Minecraft.getInstance().particleEngine;
        Particle original = ((NativeMissileParticleFactory) engine).createFireControl$makeParticle(options,
                position.x, position.y, position.z, velocity.x, velocity.y, velocity.z);
        if (original == null) return;
        if (visual.state.scale() != 1F) original.scale(visual.state.scale());
        ScheduledParticle particle = new ScheduledParticle(level, position, original, at);
        visual.prepared.add(particle); engine.add(particle);
    }

    /** Future particles neither tick nor render. Age/physics/UVs belong to the native provider. */
    private static final class ScheduledParticle extends Particle {
        final Particle original;
        final double at;
        boolean started;
        ScheduledParticle(ClientLevel level, Vec3 position, Particle original, double at) {
            super(level, position.x, position.y, position.z);
            this.original = original; this.at = at;
        }
        void cancelFuture() { if (!started) { original.remove(); remove(); } }
        @Override public ParticleRenderType getRenderType() { return original.getRenderType(); }
        @Override public AABB getBoundingBox() { return original == null ? super.getBoundingBox() : original.getBoundingBox(); }
        @Override public void tick() {
            if (animationTick < at) return;
            started = true; original.tick(); if (!original.isAlive()) remove();
        }
        @Override public void render(VertexConsumer vertices, Camera camera, float partial) {
            double now = animationTick + partial;
            if (now < at || !original.isAlive()) return;
            started = true;
            original.render(vertices, camera, partial);
        }
    }
    private static boolean finite(Vec3 value) {
        return value != null && Double.isFinite(value.x) && Double.isFinite(value.y) && Double.isFinite(value.z);
    }
    private MathematicalMissileVisuals() {}
}
