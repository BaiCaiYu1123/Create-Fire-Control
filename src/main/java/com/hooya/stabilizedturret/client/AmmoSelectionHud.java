package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.loader.MzAmmo;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;

@EventBusSubscriber(modid = StabilizedTurret.MOD_ID, value = Dist.CLIENT)
public final class AmmoSelectionHud {
    private static final long DISPLAY_MS = 2200;
    private static final long FADE_MS = 350;
    private static Component notice;
    private static long expiresAt;

    static void accept(MzAmmo ammo) {
        var fullName = Component.translatable("screen.create_fire_control.mz.ammo." + ammo.name());
        var shortName = Component.translatableWithFallback("hud.create_fire_control.ammo.short." + ammo.name(),
                fullName.getString());
        notice = Component.translatable("hud.create_fire_control.ammo.selected", shortName);
        expiresAt = Util.getMillis() + DISPLAY_MS;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void render(RenderGuiEvent.Post event) {
        if (notice == null) return;
        long remaining = expiresAt - Util.getMillis();
        if (remaining <= 0) {
            notice = null;
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.options.hideGui || minecraft.screen != null
                || ClientAimState.isPodView() || ClientTelevisionGuidanceState.isActive()) return;

        var graphics = event.getGuiGraphics();
        int alpha = (int) (255 * Math.min(remaining, FADE_MS) / FADE_MS);
        if (alpha < 4) return;
        var pose = graphics.pose();
        pose.pushPose();
        pose.translate(Math.max(6, graphics.guiWidth() / 2 - 148), graphics.guiHeight() - 37, 0);
        pose.scale(0.85f, 0.85f, 1);
        graphics.drawString(minecraft.font, notice, 0, 0, alpha << 24 | 0xFFFFFF, true);
        pose.popPose();
    }

    @SubscribeEvent
    public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        notice = null;
    }

    private AmmoSelectionHud() {}
}
