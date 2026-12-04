package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.config.AircraftHitEffectConfig;
import com.hooya.stabilizedturret.mixin.client.ParticleEngineSpriteAccessor;
import com.hooya.stabilizedturret.network.AircraftHitEffectPayload;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.particle.TextureSheetParticle;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.joml.Vector3d;

import java.util.LinkedHashMap;
import java.util.UUID;

/** Three world-space effects emitted along the damaged aircraft's recent centre path. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class AircraftHitParticles {
    private static final int MAX_EMITTERS = 16;
    private static final int MAX_SAMPLES_PER_TICK = 5;
    private static final LinkedHashMap<UUID, Emitter> EMITTERS = new LinkedHashMap<>();
    private static ClientLevel trackedLevel;

    public static void start(AircraftHitEffectPayload payload) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || !level.dimension().location().equals(payload.dimension())) return;
        if (!finite(payload.localCenter()) || !finite(payload.worldCenter()) || !Float.isFinite(payload.scale())) return;
        switchLevel(level);
        Emitter previous = EMITTERS.remove(payload.body());
        if (EMITTERS.size() >= MAX_EMITTERS) EMITTERS.pollFirstEntry();
        long now = level.getGameTime();
        var emitter = new Emitter(payload, now, previous);
        EMITTERS.put(payload.body(), emitter);
        emitter.position = emitter.center(level);
        emitter.emit(level, emitter.position, true);
    }

    public static void motion(AircraftHitEffectPayload.Motion payload) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || level != trackedLevel || !level.dimension().location().equals(payload.dimension())
                || !finite(payload.worldCenter())) return;
        Emitter emitter = EMITTERS.get(payload.body());
        if (emitter != null) emitter.acceptPosition(payload.worldCenter(), level.getGameTime());
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        switchLevel(level);
        if (level == null || minecraft.isPaused() || EMITTERS.isEmpty()) return;
        long now = level.getGameTime();
        EMITTERS.values().removeIf(emitter -> now >= emitter.expiryTick());
        for (Emitter emitter : EMITTERS.values()) {
            if (now < emitter.emissionEnd) emitter.tick(level, now);
        }
    }

    public static float requiredFarDistance() {
        Minecraft minecraft = Minecraft.getInstance();
        if (trackedLevel == null || trackedLevel != minecraft.level || EMITTERS.isEmpty()) return 0;
        Vec3 camera = minecraft.gameRenderer.getMainCamera().getPosition();
        double far = minecraft.options.getEffectiveRenderDistance() * 16.0;
        double furthest = far;
        for (Emitter emitter : EMITTERS.values()) {
            AABB bounds = emitter.trailBounds;
            if (bounds == null) continue;
            double x = Math.max(Math.abs(camera.x - bounds.minX), Math.abs(camera.x - bounds.maxX));
            double y = Math.max(Math.abs(camera.y - bounds.minY), Math.abs(camera.y - bounds.maxY));
            double z = Math.max(Math.abs(camera.z - bounds.minZ), Math.abs(camera.z - bounds.maxZ));
            furthest = Math.max(furthest, Math.sqrt(x * x + y * y + z * z));
        }
        return furthest > far ? (float) Math.min(AircraftHitEffectPayload.MAX_VIEW_DISTANCE + 512, furthest + 512) : 0;
    }

    private static void switchLevel(ClientLevel level) {
        if (trackedLevel != level) {
            trackedLevel = level;
            EMITTERS.clear();
        }
    }

    private static boolean finite(Vec3 value) {
        return Double.isFinite(value.x) && Double.isFinite(value.y) && Double.isFinite(value.z);
    }

    private static final class Emitter {
        private final UUID body;
        private final Vec3 localCenter;
        private final float scale;
        private final long emissionEnd;
        private final int particleLifetime;
        private final long expiryTick;
        private Vec3 position;
        private Vec3 remoteFrom;
        private Vec3 remoteTo;
        private long lastMotionTick;
        private AABB trailBounds;

        Emitter(AircraftHitEffectPayload payload, long now, Emitter previous) {
            body = payload.body();
            localCenter = payload.localCenter();
            scale = Mth.clamp(payload.scale(), 0.65F, 5.0F);
            position = payload.worldCenter();
            remoteFrom = position;
            remoteTo = position;
            lastMotionTick = now;
            emissionEnd = now + AircraftHitEffectConfig.emissionTicks();
            particleLifetime = AircraftHitEffectConfig.particleLifetimeTicks();
            expiryTick = previous == null ? emissionEnd + particleLifetime
                    : Math.max(emissionEnd + particleLifetime, previous.expiryTick);
            if (previous != null) trailBounds = previous.trailBounds;
        }

        long expiryTick() {
            return expiryTick;
        }

        private void acceptPosition(Vec3 next, long now) {
            remoteFrom = remoteCenter(now);
            remoteTo = next;
            lastMotionTick = now;
        }

        private Vec3 remoteCenter(long now) {
            double progress = (now - lastMotionTick) / (double) AircraftHitEffectPayload.MOTION_INTERVAL;
            return remoteFrom.lerp(remoteTo, Mth.clamp(progress, 0.0, 1.0));
        }

        void tick(ClientLevel level, long now) {
            Vec3 next = center(level);
            double distance = position.distanceTo(next);
            if (distance > 48.0 * scale) {
                // A teleport must not paint the intervening space.
                position = next;
                distance = 0.0;
            }
            int samples = Mth.clamp(Mth.ceil(distance / (0.8 * scale)), 1, MAX_SAMPLES_PER_TICK);
            boolean smoke = samples > 1 || now % 3 == 0;
            for (int i = 1; i <= samples; i++) {
                emit(level, position.lerp(next, (double) i / samples), smoke);
            }
            position = next;
        }

        Vec3 center(ClientLevel level) {
            var container = SubLevelContainer.getContainer(level);
            if (container != null && container.getSubLevel(body) instanceof ClientSubLevel subLevel && !subLevel.isRemoved()) {
                var transformed = subLevel.renderPose(1.0F)
                        .transformPosition(new Vector3d(localCenter.x, localCenter.y, localCenter.z));
                if (transformed.isFinite()) return new Vec3(transformed.x, transformed.y, transformed.z);
            }
            return remoteCenter(level.getGameTime());
        }

        void emit(ClientLevel level, Vec3 origin, boolean smoke) {
            AABB point = new AABB(origin, origin);
            trailBounds = trailBounds == null ? point : trailBounds.minmax(point);
            var engine = Minecraft.getInstance().particleEngine;
            var sprites = ((ParticleEngineSpriteAccessor) engine).createFireControl$getSpriteSets();
            for (Layer layer : Layer.ALL) {
                if (layer == Layer.BLACK_SMOKE && !smoke) continue;
                SpriteSet sprite = sprites.get(layer.id);
                if (sprite != null) engine.add(new EffectParticle(level, sprite, layer, origin, scale, particleLifetime));
            }
        }
    }

    private enum Layer {
        BLACK_SMOKE("newtrailsmokeblack", 30, 30, 10.0F, 0.025),
        // Stretch the existing flame animation windows to the configured lifetime.
        FIRE_TRAIL("fireballtanshetrailsmoke", 123, 15, 4.0F, 0.009),
        FIRE_CORE("headattackminetanshetrail_1", 8, 7, 4.0F, 0.005);

        static final Layer[] ALL = values();
        final ResourceLocation id;
        final int frames;
        final int lastFrame;
        final float size;
        final double drift;

        Layer(String id, int frames, int lastFrame, float size, double drift) {
            this.id = ResourceLocation.fromNamespaceAndPath("mianbaos_modernwarfare", id);
            this.frames = frames;
            this.lastFrame = lastFrame;
            this.size = size;
            this.drift = drift;
        }
    }

    private static final class EffectParticle extends TextureSheetParticle {
        private final SpriteSet sprites;
        private final Layer layer;

        EffectParticle(ClientLevel level, SpriteSet sprites, Layer layer, Vec3 origin, float scale, int lifetime) {
            super(level, origin.x, origin.y, origin.z);
            this.sprites = sprites;
            this.layer = layer;
            hasPhysics = false;
            this.lifetime = lifetime;
            quadSize *= layer.size * scale;
            double drift = layer.drift * scale;
            xd = (random.nextDouble() - 0.5) * drift * 2;
            yd = random.nextDouble() * drift;
            zd = (random.nextDouble() - 0.5) * drift * 2;
            setSpriteFromAge(sprites);
        }

        @Override
        public void tick() {
            xo = x;
            yo = y;
            zo = z;
            if (++age >= lifetime) {
                remove();
                return;
            }
            // Bypass Particle.move, which Sable wraps with collision queries even when hasPhysics is false.
            setPos(x + xd, y + yd, z + zd);
            int frame = Math.round(age * layer.lastFrame / (float) (lifetime - 1));
            setSprite(sprites.get(frame, layer.frames));
            alpha = Math.min(1.0F, (lifetime - age) / (lifetime * 0.15F));
        }

        // Sable also invokes these virtual methods on particle add/tick. Our coordinates are already world-space.
        public void sable$initialKickOut() {}
        public void sable$moveWithInheritedVelocity() {}

        @Override
        public void render(VertexConsumer vertices, Camera camera, float partialTick) {
            double distance = Math.sqrt(camera.getPosition().distanceToSqr(x, y, z));
            if (distance > AircraftHitEffectPayload.MAX_VIEW_DISTANCE) return;
            // Keep distant particles legible while retaining the aircraft's size multiplier.
            float originalSize = quadSize;
            quadSize *= (float) Math.max(1.0, distance / 900.0);
            try {
                super.render(vertices, camera, partialTick);
            } finally {
                quadSize = originalSize;
            }
        }

        @Override
        protected int getLightColor(float partialTick) { return LightTexture.FULL_BRIGHT; }

        @Override
        public ParticleRenderType getRenderType() { return ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT; }
    }

    private AircraftHitParticles() {}
}
