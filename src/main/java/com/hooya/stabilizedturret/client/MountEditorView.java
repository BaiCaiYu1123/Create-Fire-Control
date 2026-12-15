package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.bearing.custom.client.RotationRings;
import com.hooya.stabilizedturret.copypoly.client.ArmorEditorView;
import com.hooya.stabilizedturret.copypoly.client.EditorBlockTransform;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderHighlightEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import org.joml.Vector3d;
import org.lwjgl.glfw.GLFW;

/** Uses the polyhedron editor's render-only camera, axis projection and hit testing. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class MountEditorView {
    private final Minecraft client = Minecraft.getInstance();
    final ArmorEditorView controls;
    private final BlockPos pos;
    private final Vec3 pivot;
    private final float initialYaw, initialPitch;
    private final double initialDistance;
    private Vec3 previousOrigin;
    private boolean openingSneak;
    private RotationRings.View rotationView;
    private RotationRings rings;

    MountEditorView(BlockPos pos, Vec3 pivotOffset) {
        this.pos = pos;
        pivot = pivotOffset.add(.5, .5, .5);
        var main = client.gameRenderer.getMainCamera();
        // Give all three arrows room when opening straight down a grid axis.
        float cardinal = Math.round(main.getYRot() / 90) * 90;
        initialYaw = Math.abs(main.getYRot() - cardinal) < 13 ? cardinal + 30 : main.getYRot();
        initialPitch = Math.copySign(Math.clamp(Math.abs(main.getXRot()), 23f, 72f), main.getXRot());
        initialDistance = Math.clamp(origin().distanceTo(main.getPosition()), 2.2, 6.0);
        controls = new ArmorEditorView(pos);
        controls.start();
        openingSneak = sneakDown();
        reset();
    }

    private boolean sneakDown() {
        var key = client.options.keyShift.getKey();
        long window = client.getWindow().getWindow();
        if (key.getValue() < 0) return false;
        if (key.getType() == InputConstants.Type.MOUSE)
            return GLFW.glfwGetMouseButton(window, key.getValue()) == GLFW.GLFW_PRESS;
        return key.getType() == InputConstants.Type.KEYSYM && InputConstants.isKeyDown(window, key.getValue());
    }

    void reset() {
        controls.clear();
        previousOrigin = origin();
        var camera = controls.cameraEntity();
        var forward = Vec3.directionFromRotation(initialPitch, initialYaw);
        var right = Vec3.directionFromRotation(0, initialYaw + 90);
        var window = client.getWindow();
        double side = Math.min(108, window.getGuiScaledWidth() * .325) * 2 * initialDistance
                * Math.tan(Math.toRadians(client.options.fov().get() * .5)) / window.getGuiScaledHeight();
        var eye = previousOrigin.subtract(forward.scale(initialDistance)).subtract(right.scale(side));
        camera.absMoveTo(eye.x, eye.y - camera.getEyeHeight(), eye.z, initialYaw, initialPitch);
        camera.setOldPosAndRot();
    }

    private Vec3 origin() {
        var point = EditorBlockTransform.capture(client.level, pos, 1).transformPosition(new Vector3d(pivot.x, pivot.y, pivot.z));
        return new Vec3(point.x, point.y, point.z);
    }

    void tick(boolean enabled) {
        // The crouch click that opened the editor must not immediately fly the camera down.
        if (openingSneak && !sneakDown()) openingSneak = false;
        controls.tick(enabled && !openingSneak);
        // Follow a moving Sable plot without undoing movement relative to it.
        Vec3 current = origin();
        Entity camera = controls.cameraEntity();
        camera.setPos(camera.position().add(current.subtract(previousOrigin)));
        previousOrigin = current;
    }

    void zoom(double scroll) {
        var camera = controls.cameraEntity();
        Vec3 delta = camera.getEyePosition().subtract(origin());
        double distance = delta.length();
        if (distance < 1e-5) return;
        double target = Math.clamp(distance * Math.pow(.85, scroll), .25, Math.max(32, distance));
        camera.setPos(camera.position().add(delta.scale(target / distance - 1)));
        camera.setOldPosAndRot();
    }

    void orbit(double dx, double dy) {
        var camera = controls.cameraEntity();
        float yaw = camera.getYRot(), pitch = camera.getXRot();
        float nextPitch = Mth.clamp(pitch + (float) dy * .5f, -89.9f, 89.9f);
        float nextYaw = yaw + (float) dx * .5f;
        var center = origin();
        var relative = camera.getEyePosition().subtract(center);
        var rotated = relative.yRot(yaw * Mth.DEG_TO_RAD).xRot((pitch - nextPitch) * Mth.DEG_TO_RAD)
                .yRot(-nextYaw * Mth.DEG_TO_RAD);
        var eye = center.add(rotated);
        camera.absMoveTo(eye.x, eye.y - camera.getEyeHeight(), eye.z, nextYaw, nextPitch);
        camera.setOldPosAndRot();
    }

    @SubscribeEvent
    public static void movement(MovementInputUpdateEvent event) {
        if (Minecraft.getInstance().screen instanceof MountEditorScreen screen)
            screen.view().controls.movement(event.getInput());
    }

    @SubscribeEvent
    public static void hideGameplayHud(RenderGuiLayerEvent.Pre event) {
        if (Minecraft.getInstance().screen instanceof MountEditorScreen
                && (VanillaGuiLayers.CROSSHAIR.equals(event.getName()) || VanillaGuiLayers.HOTBAR.equals(event.getName())))
            event.setCanceled(true);
    }

    @SubscribeEvent
    public static void hideGameplayOutline(RenderHighlightEvent.Block event) {
        if (Minecraft.getInstance().screen instanceof MountEditorScreen) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void hideHand(RenderHandEvent event) {
        if (Minecraft.getInstance().screen instanceof MountEditorScreen) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void hidePlayer(RenderPlayerEvent.Pre event) {
        var mc = Minecraft.getInstance();
        if (mc.screen instanceof MountEditorScreen && event.getEntity() == mc.player) event.setCanceled(true);
    }

    @SubscribeEvent
    public static void capture(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL
                && Minecraft.getInstance().screen instanceof MountEditorScreen screen) {
            var view = screen.view();
            view.controls.captureProjection(event.getModelViewMatrix(), event.getProjectionMatrix(),
                    event.getCamera().getPosition(), event.getPartialTick().getGameTimeDeltaPartialTick(true), screen.width, screen.height);
            if (screen.rotationMode()) view.rotationView = new RotationRings.View(event, view.pos, screen.width, screen.height);
        }
    }

    double coordinate(double x, double y, Vec3 offset, int axis) {
        return controls.axis(x, y, pivot.add(offset), axis);
    }

    int pick(double x, double y, Vec3 offset) {
        Vec3 local = pivot.add(offset);
        Vec3 center = controls.project(local);
        if (center == null) return -1;
        if (Math.hypot(x - center.x, y - center.y) <= Math.max(4, 10 * ArmorEditorView.pixel())) return 3;
        return controls.pickAxis(x, y, local);
    }

    RotationRings.Drag beginRotation(double x, double y, boolean fine) {
        return rings == null ? null : rings.begin(x, y, fine);
    }

    void clearRings() {
        rings = null;
    }

    void draw(GuiGraphics g, Vec3 offset, int selected, boolean rotation, double mouseX, double mouseY) {
        Vec3 local = pivot.add(offset);
        if (rotation) {
            int highlight = selected >= 0 || rings == null ? selected : rings.pick(mouseX, mouseY);
            rings = rotationView == null ? null : rotationView.render(g, local, highlight);
            return;
        }
        Vec3 center = controls.project(local);
        if (center == null) return;
        controls.drawAxes(g, local, selected);
        // Retain a distinct uniform-scale grip at the shared pivot.
        ArmorEditorView.point(g, center, selected == 3 ? 0xffffff8b : 0xffffcd64, false, false, false, 0);
    }
}
