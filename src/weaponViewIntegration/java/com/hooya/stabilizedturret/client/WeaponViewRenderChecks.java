package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.network.WeaponViewPayload;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.renderer.LightTexture;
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
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.nio.file.*;
import java.util.*;

/** GPU comparison against the same native renderer in a standard depth-tested entity pass. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class WeaponViewRenderChecks {
    private static final UUID ID = new UUID(22, 11);
    private static final Vec3 POSITION = new Vec3(10000, 230, 10000);
    private static final List<String> TYPES = List.of("farmissile_1tanshe", "agm_1tanshe", "bombtanshe", "heavyrocketexplosiontanshe");
    private static int age, wait, type, angle;
    private static boolean launched, ready, finished;

    public static void tick() {
        if (finished) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (++age > 1600) throw new AssertionError("Render check timed out");
            if (!launched && age > 50 && mc.screen != null
                    && mc.screen.getClass().getSimpleName().equals("AccessibilityOnboardingScreen")) {
                mc.setScreen(new TitleScreen()); return;
            }
            if (!launched && age > 50 && mc.screen instanceof TitleScreen && mc.getOverlay() == null) {
                launched = true;
                mc.options.renderDistance().set(2);
                mc.options.pauseOnLostFocus = false;
                mc.createWorldOpenFlows().createFreshLevel("WeaponRender-" + System.currentTimeMillis(),
                        new LevelSettings("Weapon render QA", GameType.CREATIVE, false, Difficulty.PEACEFUL,
                                true, new GameRules(), WorldDataConfiguration.DEFAULT),
                        new WorldOptions(1234, false, false), WorldPresets::createNormalWorldDimensions, mc.screen);
                return;
            }
            if (mc.level == null || mc.player == null || ++wait < 45) return;
            mc.setScreen(null); mc.options.hideGui = true; mc.options.bobView().set(false);
            mc.getTutorial().setStep(net.minecraft.client.tutorial.TutorialSteps.NONE);
            mc.player.getAbilities().flying = true; mc.player.setDeltaMovement(Vec3.ZERO);
            mc.player.setPos(0, 230, 0);
            ClientWeaponViewState.accept(new WeaponViewPayload(mc.level.dimension().location(), ID,
                    ResourceLocation.parse("mianbaos_modernwarfare:" + TYPES.get(type)), POSITION,
                    new Vec3(1, 0, 0), age));
            setAngle("yaw", angle * 45 + 25);
            setAngle("pitch", angle % 2 == 0 ? 28 : -28);
            ready = true;
        } catch (Throwable failure) { finish(failure); }
    }

    private static void setAngle(String name, float value) throws Exception {
        var field = ClientWeaponViewState.class.getDeclaredField(name); field.setAccessible(true); field.setFloat(null, value);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void render(RenderLevelStageEvent event) {
        if (!Boolean.getBoolean("create_fire_control.weaponViewRenderChecks") || finished || !ready
                || event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) return;
        ready = false;
        Minecraft mc = Minecraft.getInstance();
        TextureTarget target = null;
        Matrix4f projection = new Matrix4f(RenderSystem.getProjectionMatrix());
        VertexSorting sorting = RenderSystem.getVertexSorting();
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST), write = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        int depthFunction = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        try {
            Files.createDirectories(Path.of("weapon-render-qa"));
            var field = ClientWeaponViewState.class.getDeclaredField("visual"); field.setAccessible(true);
            Entity model = (Entity) field.get(null);
            WeaponViewExhaust.clear();
            float partial = event.getPartialTick().getGameTimeDeltaPartialTick(true);
            Vec3 relative = ClientWeaponViewState.weaponPosition(partial).subtract(event.getCamera().getPosition());
            if (angle == 0) {
                StabilizedTurret.LOGGER.info("WEAPON RENDER {} depth={} write={} function={} fbo={} projectionDelta={}",
                        TYPES.get(type), depth, write, depthFunction, GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING),
                        matrixDifference(projection, event.getProjectionMatrix()));
                try (var screen = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    screen.writeToFile(Path.of("weapon-render-qa", TYPES.get(type) + "-world.png"));
                }
            }
            target = new TextureTarget(512, 512, true, Minecraft.ON_OSX);
            target.setClearColor(.15F, .15F, .15F, 1);
            target.clear(Minecraft.ON_OSX); target.bindWrite(true);
            RenderSystem.setProjectionMatrix(projection, sorting);
            if (depth) RenderSystem.enableDepthTest(); else RenderSystem.disableDepthTest();
            RenderSystem.depthMask(write); RenderSystem.depthFunc(depthFunction);
            ClientWeaponViewState.render(event);
            try (var actual = Screenshot.takeScreenshot(target)) {
                target.clear(Minecraft.ON_OSX); target.bindWrite(true);
                RenderSystem.setProjectionMatrix(event.getProjectionMatrix(), VertexSorting.DISTANCE_TO_ORIGIN);
                RenderSystem.enableDepthTest(); RenderSystem.depthMask(true); RenderSystem.depthFunc(GL11.GL_LEQUAL);
                RenderSystem.getModelViewStack().pushMatrix().set(event.getModelViewMatrix()); RenderSystem.applyModelViewMatrix();
                try {
                    if (mc.level.effects().constantAmbientLight()) com.mojang.blaze3d.platform.Lighting.setupNetherLevel();
                    else com.mojang.blaze3d.platform.Lighting.setupLevel();
                    PoseStack pose = new PoseStack();
                    var buffers = mc.renderBuffers().bufferSource();
                    mc.getEntityRenderDispatcher().render(model, relative.x, relative.y, relative.z,
                            model.getYRot(), partial, pose, buffers, LightTexture.FULL_BRIGHT);
                    buffers.endBatch();
                } finally { RenderSystem.getModelViewStack().popMatrix(); RenderSystem.applyModelViewMatrix(); }
                try (var expected = Screenshot.takeScreenshot(target)) {
                    int changed = 0, bodyPixels = 0;
                    int background = expected.getPixelRGBA(0, 0) & 0xFFFFFF;
                    for (int y = 0; y < 512; y++) for (int x = 0; x < 512; x++) {
                        int a = actual.getPixelRGBA(x, y), b = expected.getPixelRGBA(x, y);
                        if ((b & 0xFFFFFF) != background) bodyPixels++;
                        if (a != b) changed++;
                    }
                    String prefix = TYPES.get(type) + "-" + angle;
                    actual.writeToFile(Path.of("weapon-render-qa", prefix + "-actual.png"));
                    expected.writeToFile(Path.of("weapon-render-qa", prefix + "-reference.png"));
                    StabilizedTurret.LOGGER.info("WEAPON RENDER comparison {} changed={} body={}", prefix, changed, bodyPixels);
                    if (bodyPixels < 50 || changed > Math.max(8, bodyPixels / 100))
                        throw new AssertionError(prefix + " differs from native opaque depth rendering: " + changed + "/" + bodyPixels);
                }
            }
            if (++angle == 8) { angle = 0; type++; ClientWeaponViewState.clear(); }
            if (type == TYPES.size()) finish(null);
        } catch (Throwable failure) { finish(failure); }
        finally {
            if (target != null) target.destroyBuffers();
            mc.getMainRenderTarget().bindWrite(true);
            RenderSystem.setProjectionMatrix(projection, sorting);
            RenderSystem.depthFunc(depthFunction); RenderSystem.depthMask(write);
            if (depth) RenderSystem.enableDepthTest(); else RenderSystem.disableDepthTest();
        }
    }

    private static float matrixDifference(Matrix4f a, Matrix4f b) {
        float[] left = a.get(new float[16]), right = b.get(new float[16]);
        float maximum = 0;
        for (int i = 0; i < 16; i++) maximum = Math.max(maximum, Math.abs(left[i] - right[i]));
        return maximum;
    }

    private static void finish(Throwable failure) {
        finished = true;
        if (failure != null) StabilizedTurret.LOGGER.error("WEAPON RENDER CHECK FAILED", failure);
        try { Files.writeString(Path.of("weapon-view-client-result.txt"), failure == null ? "PASS" : "FAIL: " + failure); }
        catch (Exception error) { throw new RuntimeException(error); }
        finally { Minecraft.getInstance().stop(); }
    }
}
