package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.network.WeaponViewPayload;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.*;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.nio.file.*;
import java.util.*;

/** Runs the installed shader pack and compares actual world depth with a native entity pass. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class WeaponViewShaderChecks {
    private static final UUID ID = new UUID(22, 1122);
    private static final Vec3 POSITION = new Vec3(10000, 230, 10000);
    private static final List<String> TYPES = List.of("farmissile_1tanshe", "agm_1tanshe", "bombtanshe", "heavyrocketexplosiontanshe");
    private static int age, wait, type, angle, warmup;
    private static boolean launched, ready, captured, finished;
    private static Throwable pendingFailure;

    public static void tick() {
        if (finished) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (++age > 1800) throw new AssertionError("Shader render check timed out");
            if (!launched && age > 50 && mc.screen != null
                    && mc.screen.getClass().getSimpleName().equals("AccessibilityOnboardingScreen")) {
                mc.setScreen(new TitleScreen()); return;
            }
            if (!launched && age > 50 && mc.screen instanceof TitleScreen && mc.getOverlay() == null) {
                launched = true;
                mc.options.renderDistance().set(2); mc.options.fov().set(30);
                mc.options.pauseOnLostFocus = false;
                mc.createWorldOpenFlows().createFreshLevel("WeaponShader-" + System.currentTimeMillis(),
                        new LevelSettings("Weapon shader QA", GameType.CREATIVE, false, Difficulty.PEACEFUL,
                                true, new GameRules(), WorldDataConfiguration.DEFAULT),
                        new WorldOptions(1234, false, false), WorldPresets::createNormalWorldDimensions, mc.screen);
                return;
            }
            if (mc.level == null || mc.player == null || ++wait < 45) return;
            mc.setScreen(null); mc.options.hideGui = true; mc.options.bobView().set(false);
            mc.getTutorial().setStep(net.minecraft.client.tutorial.TutorialSteps.NONE);
            mc.player.getAbilities().flying = true; mc.player.setDeltaMovement(Vec3.ZERO); mc.player.setPos(0, 230, 0);
            ClientWeaponViewState.accept(new WeaponViewPayload(mc.level.dimension().location(), ID,
                    ResourceLocation.parse("mianbaos_modernwarfare:" + TYPES.get(type)), POSITION,
                    new Vec3(1, 0, 0), age));
            setAngle("yaw", angle * 45 + 25); setAngle("pitch", angle % 2 == 0 ? 28 : -28);
            ready = true;
        } catch (Throwable failure) { finish(failure); }
    }

    private static void setAngle(String name, float value) throws Exception {
        var field = ClientWeaponViewState.class.getDeclaredField(name); field.setAccessible(true); field.setFloat(null, value);
    }

    private static Object pipeline() throws Exception {
        Class<?> iris = Class.forName("net.irisshaders.iris.Iris");
        Object manager = iris.getMethod("getPipelineManager").invoke(null);
        Object pipeline = ((Optional<?>) manager.getClass().getMethod("getPipeline").invoke(manager)).orElseThrow();
        var inWorld = pipeline.getClass().getDeclaredField("isRenderingWorld"); inWorld.setAccessible(true);
        require(inWorld.getBoolean(pipeline), "Entity geometry was drawn outside the shader's world pass");
        require(ThermalRenderMode.isShaderPackInUseNow(), "The selected shader pack is disabled");
        return pipeline;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void render(RenderLevelStageEvent event) {
        if (!Boolean.getBoolean("create_fire_control.weaponViewShaderChecks") || finished || !ready) return;
        Minecraft mc = Minecraft.getInstance();
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            try {
                Files.createDirectories(Path.of("weapon-shader-qa"));
                try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    image.writeToFile(Path.of("weapon-shader-qa", TYPES.get(type) + "-" + angle + ".png"));
                }
                if (warmup++ == 0) { ready = false; return; }
                require(captured, "Missing shader depth verification");
                if (pendingFailure != null) throw pendingFailure;
                if (++angle == 8) { angle = 0; type++; ClientWeaponViewState.clear(); }
                ready = false; captured = false;
                if (type == TYPES.size()) finish(null);
            } catch (Throwable failure) { finish(failure); }
            return;
        }
        // Iris may defer opaque entity batches until it starts translucency. Inspect after that flush.
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || warmup == 0 || captured) return;
        captured = true;
        FloatBuffer before = null, after = null;
        int previousRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int width = mc.getMainRenderTarget().viewWidth, height = mc.getMainRenderTarget().viewHeight;
        try {
            Object pipeline = pipeline();
            var field = ClientWeaponViewState.class.getDeclaredField("visual"); field.setAccessible(true);
            Entity model = (Entity) field.get(null);
            float partial = event.getPartialTick().getGameTimeDeltaPartialTick(true);
            Vec3 relative = ClientWeaponViewState.weaponPosition(partial).subtract(event.getCamera().getPosition());
            before = MemoryUtil.memAllocFloat(width * height); after = MemoryUtil.memAllocFloat(width * height);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
            GL11.glReadPixels(0, 0, width, height, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, before);
            // Standard world entity draw, inside the active pack and its own native render type.
            RenderSystem.getModelViewStack().pushMatrix().set(event.getModelViewMatrix()); RenderSystem.applyModelViewMatrix();
            try (ByteBufferBuilder storage = new ByteBufferBuilder(1024 * 1024)) {
                var buffers = MultiBufferSource.immediate(storage);
                mc.getEntityRenderDispatcher().render(model, relative.x, relative.y, relative.z,
                        model.getYRot(), partial, new PoseStack(), buffers, LightTexture.FULL_BRIGHT);
                buffers.endBatch();
            } finally { RenderSystem.getModelViewStack().popMatrix(); RenderSystem.applyModelViewMatrix(); }
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING));
            GL11.glReadPixels(0, 0, width, height, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, after);
            int body = 0, wrong = 0;
            for (int i = 0; i < width * height; i++) {
                float expected = after.get(i);
                if (expected < .99999F) {
                    body++;
                    if (Math.abs(before.get(i) - expected) > .00001F) wrong++;
                }
            }
            StabilizedTurret.LOGGER.info("WEAPON SHADER {}-{} pipeline={} depthPixels={} mismatch={}",
                    TYPES.get(type), angle, pipeline.getClass().getSimpleName(), body, wrong);
            require(body > 100, "Native entity did not reach the shader's depth attachment");
            require(wrong <= Math.max(8, body / 100), "Missile depth differs from native shader entities: " + wrong + "/" + body);
            require(mc.level.getChunkSource().getChunk(625, 625,
                    net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false) == null, "Shader view loaded a remote chunk");
        } catch (Throwable failure) { pendingFailure = failure; }
        finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousRead);
            if (before != null) MemoryUtil.memFree(before);
            if (after != null) MemoryUtil.memFree(after);
        }
    }

    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    private static void finish(Throwable failure) {
        finished = true;
        if (failure != null) StabilizedTurret.LOGGER.error("WEAPON SHADER CHECK FAILED", failure);
        try { Files.writeString(Path.of("weapon-view-client-result.txt"), failure == null ? "PASS" : "FAIL: " + failure); }
        catch (Exception error) { throw new RuntimeException(error); }
        finally { Minecraft.getInstance().stop(); }
    }
}
