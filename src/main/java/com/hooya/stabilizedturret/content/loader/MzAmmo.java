package com.hooya.stabilizedturret.content.loader;

import com.hooya.stabilizedturret.StabilizedTurret;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** Registered MZ cartridge types. APCR has assets but no registration in MW 0.0.6v. */
public enum MzAmmo {
    STANDARD("apfsds", true), AP("ap"), APDS("apds"), APFSDS("apfsds"), APHE("aphe"),
    HE("he"), HEF("hef"), HEAP("heap"), CANISTER("canister"), SMOKE("smoke"),
    ANNIHILATION("annihilation", true);

    public static final List<MzAmmo> TYPES = List.of(values());
    public final ResourceLocation cartridge;
    public final ResourceLocation round;

    MzAmmo(String name) { this(name, false); }

    MzAmmo(String name, boolean internal) {
        String namespace = internal ? StabilizedTurret.MOD_ID : "cbcmodernwarfare";
        String prefix = name + (internal ? "_medium_cannon_" : "_mediumcannon_");
        cartridge = ResourceLocation.fromNamespaceAndPath(namespace, prefix + "cartridge");
        round = ResourceLocation.fromNamespaceAndPath(namespace, prefix + "round");
    }

    public ItemStack stack() {
        return BuiltInRegistries.ITEM.get(cartridge).getDefaultInstance();
    }

    boolean isAvailable() {
        return BuiltInRegistries.ITEM.containsKey(cartridge);
    }

    // Always store a complete single cartridge. Never replace a crafted projectile with
    // the default item: its nested components carry the individual fuze and tracer.
    ItemStack prepare(ItemStack input) {
        if (!isAvailable()) return ItemStack.EMPTY;
        if (this == STANDARD || this == ANNIHILATION) return input.copyWithCount(1);
        return ModernWarfare.prepare(this, input);
    }

    private static final class ModernWarfare {
        static boolean fuzedRound(ItemStack stack) {
            return stack.getItem() instanceof riftyboi.cbcmodernwarfare.munitions.medium_cannon.FuzedMediumItemMunition
                    && riftyboi.cbcmodernwarfare.munitions.ItemStackDataUtil.getFuze(stack).getItem()
                    instanceof rbasamoyai.createbigcannons.munitions.fuzes.FuzeItem;
        }

        static ItemStack prepare(MzAmmo type, ItemStack input) {
            var roundItem = BuiltInRegistries.ITEM.get(type.round);
            if (roundItem == net.minecraft.world.item.Items.AIR) return ItemStack.EMPTY;
            boolean loose = input.is(roundItem);
            ItemStack stored = loose ? type.stack() : input.copyWithCount(1);
            if (stored.isEmpty()) return ItemStack.EMPTY;
            var inner = loose ? input.copyWithCount(1) :
                    riftyboi.cbcmodernwarfare.munitions.medium_cannon.MediumcannonCartridgeItem.getProjectileStack(stored);
            if (inner.isEmpty()) inner = roundItem.getDefaultInstance();
            if (!inner.is(roundItem)) return ItemStack.EMPTY;
            riftyboi.cbcmodernwarfare.munitions.medium_cannon.MediumcannonCartridgeItem.writeProjectile(inner, stored);
            return stored;
        }
    }

    public static @Nullable MzAmmo of(ItemStack stack) {
        if (stack.isEmpty()) return null;
        var id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        for (MzAmmo type : TYPES) {
            if (type.cartridge.equals(id)) return type;
            if (type.round.equals(id) && type != STANDARD && type != ANNIHILATION && type.isAvailable()
                    && ModernWarfare.fuzedRound(stack)) return type;
        }
        return null;
    }

    static @Nullable MzAmmo read(String name) {
        for (MzAmmo type : TYPES) if (type.name().equals(name)) return type;
        return null;
    }
}
