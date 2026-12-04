package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.config.FireControlSettings;
import com.hooya.stabilizedturret.content.missile.impact.BallisticImpact;
import com.hooya.stabilizedturret.network.MathematicalMissilePayload;
import com.hooya.stabilizedturret.network.MissileRemoteRemovalPayload;
import com.hooya.stabilizedturret.network.MissileRemoteStatePayload;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.*;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import java.nio.file.*;
import java.util.*;

/** Actual client model/particle factory smoke test and review screenshots. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class MathematicalMissileClientChecks {
    private static final boolean REMOTE_IMPACT_ONLY = Boolean.getBoolean("create_fire_control.remoteImpactChecks");
    private static final Vec3 REMOTE_IMPACT = new Vec3(8192.5, 230, 8192.5);
    private static int age, wait, stage;
    private static boolean launched, finished;
    private static boolean originalBlockDamage;
    private static net.minecraft.world.entity.Entity camera;
    private static final List<String> TYPES = List.of("farmissile_1tanshe", "farmissile_2tanshe",
            "missile_2tanshe", "medium_aim_missile_2tanshe", "closemissile_1tanshe", "closemissile_2tanshe",
            "mica_em_tanshe", "aim_120_tanshe", "agm_1tanshe", "agm_2tanshe", "agm_3tanshe", "agm_4tanshe",
            "missiletanshe", "antiairmissiletanshe", "cruisemissiletanshe", "cruisemissilelowtanshe",
            "nuclearcruisemissiletanshe", "groundnuclearcruisemissiletanshe", "groundmissiletanshe",
            "groundmissile_2tanshe", "groundmissile_3tanshe", "groundmissile_4tanshe");
    private static final List<UUID> IDS = TYPES.stream().map(path -> UUID.nameUUIDFromBytes(path.getBytes(java.nio.charset.StandardCharsets.UTF_8))).toList();
    private static final List<String> LAUNCH_POSE_MODELS = List.of(
            "farmissile_1tanshe", "aim_120_tanshe", "mica_em_tanshe", "medium_aim_missile_2tanshe");
    private static final UUID TURNING_MICA = UUID.randomUUID();
    private static final ResourceLocation MICA_TYPE = ResourceLocation.parse("mianbaos_modernwarfare:mica_em_tanshe");
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void tick(ClientTickEvent.Post event) {
        if (!Boolean.getBoolean("create_fire_control.missileClientChecks") || finished) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            age++;
            if (!launched && age > 80 && mc.screen != null && mc.screen.getClass().getSimpleName().equals("AccessibilityOnboardingScreen")) { mc.setScreen(new TitleScreen()); return; }
            if (!launched && age > 80 && mc.screen instanceof TitleScreen && mc.getOverlay() == null) {
                launched = true;
                mc.createWorldOpenFlows().createFreshLevel("MissileMath-" + System.currentTimeMillis(),
                        new LevelSettings("Missile math QA", GameType.CREATIVE, false, Difficulty.PEACEFUL, true,
                                new GameRules(), WorldDataConfiguration.DEFAULT), new WorldOptions(1234, false, false),
                        WorldPresets::createNormalWorldDimensions, mc.screen);
                return;
            }
            if (mc.level == null || mc.player == null) return;
            if (stage == 0) {
                if (++wait < 60) return;
                mc.setScreen(null); mc.getTutorial().setStep(net.minecraft.client.tutorial.TutorialSteps.NONE);
                mc.getToasts().clear(); mc.options.hideGui = true; mc.options.pauseOnLostFocus = false;
                mc.options.bobView().set(false); mc.options.fov().set(70);
                mc.player.getAbilities().flying = true;
                mc.player.setPos(0, 230, 0); mc.player.setYRot(0); mc.player.setXRot(0);
                mc.getSingleplayerServer().execute(() -> {
                    var player = mc.getSingleplayerServer().getPlayerList().getPlayers().getFirst();
                    player.getAbilities().flying = true; player.teleportTo(0, 230, 0);
                });
                stage = 1; wait = 0;
            }
            if (REMOTE_IMPACT_ONLY) {
                verifyRemoteImpact(mc);
                return;
            }
            mc.player.setDeltaMovement(Vec3.ZERO); mc.player.setYRot(0); mc.player.setXRot(0);
            List<MathematicalMissilePayload.State> states = new ArrayList<>();
            Vec3 frameVelocity = stage == 1 ? new Vec3(.15, 0, .05) : new Vec3(34.03, 0, 0);
            Vec3 translation = frameVelocity.scale(wait);
            if (stage == 2) {
                if (camera == null) camera = net.minecraft.world.entity.EntityType.ARMOR_STAND.create(mc.level);
                camera.setPos(translation.x, 230, translation.z);
                camera.setYRot(0); camera.setXRot(0); camera.setOldPosAndRot();
                mc.setCameraEntity(camera);
            }
            for (int i = 0; i < TYPES.size(); i++) {
                Vec3 position = new Vec3((i % 6 - 2.5) * 4, 236 - i / 6 * 3.5, 23 + i / 6 * 2).add(translation);
                // Stable grid to inspect all native model variants. Stage 2 additionally
                // exercises the full 2-Mach prepared smoke segment away from the camera.
                Vec3 velocity = frameVelocity;
                boolean launchPose = stage == 1 && wait == 0 && LAUNCH_POSE_MODELS.contains(TYPES.get(i));
                float yaw = launchPose ? 0 : 90;
                states.add(new MathematicalMissilePayload.State(IDS.get(i), ResourceLocation.parse("mianbaos_modernwarfare:" + TYPES.get(i)),
                        position.subtract(velocity), position, velocity, yaw, 0, yaw, 0, 20, launchPose ? 1 : 20, 20, 20));
            }
            MathematicalMissileVisuals.accept(new MathematicalMissilePayload(mc.level.dimension().location(), age, states, List.of()));
            require(IDS.stream().allMatch(id -> MathematicalMissileVisuals.find(id) != null), "Missing native model adapters");
            if (stage == 1 && wait == 0) {
                verifyRenderedLaunchPose(mc);
                verifyRenderedTurn(mc);
            }
            if (stage == 1 && wait == 1) {
                verifyModelHeading(mc, MathematicalMissileVisuals.find(TURNING_MICA), false, "MICA predicted segment");
                MathematicalMissileVisuals.accept(new MathematicalMissilePayload(mc.level.dimension().location(), age,
                        List.of(), List.of(TURNING_MICA)));
            }
            if (++wait == 35) {
                verifyParticles(mc);
                Files.createDirectories(Path.of("missile-math-qa"));
                try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) { image.writeToFile(Path.of("missile-math-qa", "stage-" + stage + ".png")); }
                if (stage == 1) { stage = 2; wait = 0; }
                else {
                    MathematicalMissileVisuals.accept(new MathematicalMissilePayload(mc.level.dimension().location(), age, List.of(), IDS));
                    require(IDS.stream().allMatch(id -> MathematicalMissileVisuals.find(id) == null), "Removal left model adapters alive");
                    finish(mc, null);
                }
            }
            require(age < 5000, "Client check timed out");
        } catch (Throwable failure) { finish(mc, failure); }
    }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }

    private static void verifyRemoteImpact(Minecraft mc) throws Exception {
        var server = mc.getSingleplayerServer();
        var chunk = new ChunkPos(net.minecraft.core.BlockPos.containing(REMOTE_IMPACT));
        if (stage == 1) {
            camera = net.minecraft.world.entity.EntityType.ARMOR_STAND.create(mc.level);
            camera.setPos(REMOTE_IMPACT.subtract(0, 0, 24));
            camera.setYRot(0);
            camera.setXRot(0);
            camera.setOldPosAndRot();
            mc.setCameraEntity(camera);
            originalBlockDamage = FireControlSettings.weaponBlockDamageEnabled();
            server.submit(() -> {
                require(FireControlSettings.setWeaponBlockDamage(false), "cannot disable block damage");
                require(BallisticImpact.detonate(server.overworld(), UUID.randomUUID(), REMOTE_IMPACT),
                        "visual-only impact was rejected by the server");
            }).join();
            stage = 2;
            return;
        }
        if (++wait < 15) return;
        try {
            var queues = net.minecraft.client.particle.ParticleEngine.class.getDeclaredField("particles");
            queues.setAccessible(true);
            boolean emitted = false;
            for (Object queue : ((Map<?, ?>) queues.get(mc.particleEngine)).values()) {
                for (Object entry : (Iterable<?>) queue) {
                    var particle = (net.minecraft.client.particle.Particle) entry;
                    if (particle.getBoundingBox().getCenter().distanceToSqr(REMOTE_IMPACT) < 100 * 100) emitted = true;
                }
            }
            require(emitted, "the client did not spawn particles at the detached ballistic impact");
            require(mc.level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null,
                    "the client installed the remote impact chunk");
            require(server.submit(() -> server.overworld().getChunkSource().getChunkNow(chunk.x, chunk.z) == null).join(),
                    "the server loaded the remote impact chunk");
        } finally {
            server.submit(() -> FireControlSettings.setWeaponBlockDamage(originalBlockDamage)).join();
        }
        StabilizedTurret.LOGGER.info("REMOTE IMPACT CHECK: ballistic particles rendered with no client or server impact chunk");
        finish(mc, null);
    }

    private static void verifyRenderedLaunchPose(Minecraft mc) {
        for (String type : LAUNCH_POSE_MODELS) {
            var model = MathematicalMissileVisuals.find(IDS.get(TYPES.indexOf(type)));
            verifyModelHeading(mc, model, false, type + " math launch");
            var id = UUID.randomUUID();
            var rotation = new org.joml.Quaternionf().rotationX((float) (Math.PI / 2));
            MissileLongRangeEffects.acceptRemoteState(new MissileRemoteStatePayload(id,
                    ResourceLocation.parse("mianbaos_modernwarfare:" + type), 0, 230, 15,
                    .15, 0, .05, rotation.x, rotation.y, rotation.z, rotation.w, false, age, 1));
            var nativeProxy = MissileLongRangeEffects.getRemoteVisual(id);
            require(nativeProxy != null, "missing remote ignition proxy for " + type);
            verifyModelHeading(mc, nativeProxy, false, type + " native ignition proxy");
            MissileLongRangeEffects.removeRemote(new MissileRemoteRemovalPayload(mc.level.dimension().location(), id));
        }
        StabilizedTurret.LOGGER.info("MATH MISSILE CLIENT: far, AIM-120, MICA and medium model vertices follow the launch pose in math and native ignition proxies");
    }

    private static void verifyRenderedTurn(Minecraft mc) {
        var dimension = mc.level.dimension().location();
        Vec3 start = new Vec3(0, 230, 15);
        Vec3 end = start.add(4, 0, 0);
        // Completed travel points across the synchronized +Z body heading and the next command.
        var turn = new MathematicalMissilePayload.State(TURNING_MICA, MICA_TYPE, start, end,
                new Vec3(0, 0, 4), 0, 0, 0, 0, 14, 14, 0, 0);
        MathematicalMissileVisuals.accept(new MathematicalMissilePayload(dimension, age, List.of(turn), List.of()));
        verifyModelHeading(mc, MathematicalMissileVisuals.find(TURNING_MICA), true, "MICA completed segment");

        var id = UUID.randomUUID();
        var rotation = new org.joml.Quaternionf().rotationX((float) (Math.PI / 2));
        for (Vec3 position : List.of(start, end)) {
            MissileLongRangeEffects.acceptRemoteState(new MissileRemoteStatePayload(id, MICA_TYPE,
                    position.x, position.y, position.z, 0, 0, 4,
                    rotation.x, rotation.y, rotation.z, rotation.w, false, age, 14));
        }
        verifyModelHeading(mc, MissileLongRangeEffects.getRemoteVisual(id), true, "MICA native turn proxy");
        MissileLongRangeEffects.removeRemote(new MissileRemoteRemovalPayload(dimension, id));
        StabilizedTurret.LOGGER.info("MATH MISSILE CLIENT: MICA model follows completed travel during a sharp turn");
    }

    private static void verifyModelHeading(Minecraft mc, net.minecraft.world.entity.Entity model, boolean alongX, String label) {
        Vec3 movement = model.getDeltaMovement();
        var vertices = new ModelBounds();
        mc.getEntityRenderDispatcher().render(model, 0, 0, 0, model.getYRot(), .5F, new PoseStack(),
                renderType -> vertices, 15728880);
        float spanX = vertices.maxX - vertices.minX;
        float spanZ = vertices.maxZ - vertices.minZ;
        require(alongX ? spanX > 1.8 * spanZ : spanZ > 1.8 * spanX,
                label + " model vertices did not follow the expected display heading (X=" + spanX + ", Z=" + spanZ + ")");
        require(model.getDeltaMovement().equals(movement), label + " draw changed the flight movement");
    }

    private static final class ModelBounds implements VertexConsumer {
        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
        float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
            return this;
        }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
        @Override public VertexConsumer setUv(float u, float v) { return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
    }

    private static void verifyParticles(Minecraft mc) throws Exception {
        var field = net.minecraft.client.particle.ParticleEngine.class.getDeclaredField("particles");
        field.setAccessible(true);
        var queues = (Map<?, ?>) field.get(mc.particleEngine);
        List<Object> particles = new ArrayList<>();
        for (Object queue : queues.values()) for (Object particle : (Iterable<?>) queue) particles.add(particle);
        var pending = net.minecraft.client.particle.ParticleEngine.class.getDeclaredField("particlesToAdd"); pending.setAccessible(true);
        for (Object particle : (Iterable<?>) pending.get(mc.particleEngine)) particles.add(particle);
        int visible = 0, future = 0;
        var clock = MathematicalMissileVisuals.class.getDeclaredField("animationTick"); clock.setAccessible(true);
        long now = clock.getLong(null);
        for (Object particle : particles) {
            if (!particle.getClass().getName().contains("MathematicalMissileVisuals$ScheduledParticle")) continue;
            var originalField = particle.getClass().getDeclaredField("original"); originalField.setAccessible(true);
            var atField = particle.getClass().getDeclaredField("at"); atField.setAccessible(true);
            var startedField = particle.getClass().getDeclaredField("started"); startedField.setAccessible(true);
            Object original = originalField.get(particle);
            require(original.getClass().getName().startsWith("net.mcreator.myfirstmod.client.particle."), "Particle provider was substituted");
            if (startedField.getBoolean(particle)) visible++;
            if (!startedField.getBoolean(particle) && atField.getDouble(particle) > now + 1) {
                future++;
                require(((com.hooya.stabilizedturret.mixin.client.ParticleAccessor) original).createFireControl$getAge() == 0,
                        "Future native particles aged before their display time");
            }
        }
        require(visible > 0, "No scheduled native particle reached rendering/ticking");
        require(future > 0, "No native particles prepared for the next frame");
        StabilizedTurret.LOGGER.info("MATH MISSILE CLIENT: {} started native particles, {} future particles with age zero", visible, future);
    }
    private static void finish(Minecraft mc, Throwable failure) {
        finished = true;
        if (failure != null) StabilizedTurret.LOGGER.error("MATH MISSILE CLIENT CHECK FAILED", failure);
        try { Files.writeString(Path.of("mathematical-missile-client-result.txt"), failure == null ? "PASS" : "FAIL: " + failure); }
        catch (Exception error) { throw new RuntimeException(error); }
        finally { mc.stop(); }
    }
}
