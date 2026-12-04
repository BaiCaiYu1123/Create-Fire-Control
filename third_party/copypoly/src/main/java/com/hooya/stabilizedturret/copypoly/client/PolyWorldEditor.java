// SPDX-License-Identifier: MIT
// Copyright (c) 2026 caca
// CopyPoly 1.9.1; see third_party/copypoly/LICENSE.

package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.copypoly.Copypoly;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;

@EventBusSubscriber(modid=Copypoly.MODID,value=Dist.CLIENT)
public final class PolyWorldEditor {
    public interface CameraView {
        Entity editorCamera();
    }

    /** The editor marker is used for rendering only. Gameplay retains its own camera entity. */
    public static Entity editorCamera() {
        return Minecraft.getInstance().screen instanceof CameraView view ? view.editorCamera() : null;
    }

    @SubscribeEvent public static void player(RenderPlayerEvent.Pre event) {
        var mc=Minecraft.getInstance();
        if(event.getEntity()==mc.player && mc.screen instanceof PolyScreen screen && screen.worldCameraActive()
                && mc.gameRenderer.getMainCamera().getPosition().distanceToSqr(mc.player.getEyePosition())<1)
            event.setCanceled(true);
    }
    @SubscribeEvent public static void hand(RenderHandEvent event) {
        if(Minecraft.getInstance().screen instanceof PolyScreen screen && screen.worldCameraActive())event.setCanceled(true);
    }
    @SubscribeEvent public static void movement(MovementInputUpdateEvent event) {
        if(Minecraft.getInstance().screen instanceof PolyScreen screen)screen.updateMovement(event.getInput());
    }
    @SubscribeEvent public static void captureView(RenderLevelStageEvent event) {
        if(event.getStage()==RenderLevelStageEvent.Stage.AFTER_LEVEL && Minecraft.getInstance().screen instanceof PolyScreen screen)
            screen.captureWorldView(event.getModelViewMatrix(),event.getProjectionMatrix(),event.getCamera().getPosition(),
                    event.getPartialTick().getGameTimeDeltaPartialTick(true));
    }
}
