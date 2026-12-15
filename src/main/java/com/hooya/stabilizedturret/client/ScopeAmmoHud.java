package com.hooya.stabilizedturret.client;

import com.hooya.stabilizedturret.content.loader.MzAmmo;
import com.hooya.stabilizedturret.content.loader.MzLoaderAutomation.ScopeAmmo;
import com.hooya.stabilizedturret.network.ScopeAmmoPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;

/** The selected cartridge's icon and remaining live rounds in the loaders and cannon chamber. */
public final class ScopeAmmoHud {
    private static ScopeAmmo ammo = ScopeAmmo.EMPTY;
    private static ItemStack icon = ItemStack.EMPTY;

    public static void accept(ScopeAmmoPayload payload) {
        accept(payload.remaining() < 0 ? ScopeAmmo.EMPTY : new ScopeAmmo(MzAmmo.STANDARD, payload.remaining()));
    }

    static void accept(ScopeAmmo state) {
        if (!ClientAimState.isScoped() || ClientAimState.isPodView()) state = ScopeAmmo.EMPTY;
        if (state.type() != ammo.type()) icon = state.type() == null ? ItemStack.EMPTY : state.type().stack();
        ammo = state;
    }

    static void clear() {
        ammo = ScopeAmmo.EMPTY;
        icon = ItemStack.EMPTY;
    }

    static boolean visible() {
        return ammo.type() != null && ClientAimState.isScoped() && !ClientAimState.isPodView()
                && !ClientWeaponViewState.isActive();
    }

    static void draw(GuiGraphics graphics) {
        if (!visible()) return;
        float scale = graphics.guiHeight() / 800.0F;
        graphics.pose().pushPose();
        // Left margin matches the zoom readout; the badge sits just above it.
        graphics.pose().translate(12, graphics.guiHeight() - 112 * scale, 0);
        graphics.pose().scale(2 * scale, 2 * scale, 1);
        if (!icon.isEmpty()) graphics.renderItem(icon, 0, 0);
        graphics.drawString(Minecraft.getInstance().font, Integer.toString(ammo.remaining()), 20, 4, 0xFFFFFFFF, true);
        graphics.pose().popPose();
    }

    private ScopeAmmoHud() {}
}
